# Isolated FFmpeg bindings

WaterMedia 3.0.3 loads its own FFmpeg 9.0.2 next to another mod that ships the same
`org.bytedeco.*` packages (the reported conflict is Flashback 0.43.6, which bundles an
unrelocated FFmpeg 8.1.2). Before this change a Fabric instance resolved
`org.bytedeco.ffmpeg.global.avformat` to whichever mod jar came first, so `FFTool.startTLS`
ran against 8.1.2 bindings and 8.1.2 natives and failed with
`(wm_err:0459-…) Failed to start native TLS due to missing FFmpeg transport security patches`,
taking every video down with it.

## Why isolation, and why not relocation

* Relocating `org.bytedeco.*` breaks the JNI entry points: JavaCPP registers
  `Java_org_bytedeco_…` symbols, and renamed classes find no native method.
* Aligning versions cannot work either: two identical class names on one class path are one
  class, and WaterMedia needs its own build (the TLS transport patches).
* A single class loader resolves a class name once, so WaterMedia must not expose
  `org.bytedeco.*` to the shared class path at all.

## The shape of the fix

1. **The bindings ride as plain resources, not classes.** `watermedia.jar` carries
   `META-INF/watermedia/bytedeco/{ffmpeg-9.0.2-1.5.14.jar, javacpp-1.5.14.jar, manifest.properties}`
   and `META-INF/watermedia/javacpp/javacpp-1.5.14-<platform>.jar` plus its manifest. They are
   deliberately **not** merged with `include`, and **not** nested under `META-INF/jars/`, so no
   loader puts them on the shared class path.

2. **An isolated loader owns the bindings.** `org.watermedia.internal.ffmpeg.Backend` extracts the
   embedded jars next to the other provisioned files (SHA-256 verified), builds a
   `URLClassLoader` over `watermedia.jar` + those jars, and defines `org.bytedeco.*` and
   `org.watermedia.ffmpeg.*` there. Everything else — the public API, the engines, the players —
   keeps resolving from the shared loader, so both sides share one identity for the types they
   exchange.

3. **The FFmpeg code moved behind the loader.** `org.watermedia.ffmpeg` holds the implementation
   (`FFmpeg` root, `FFDecoder`, `FrameQueue`, `PacketQueue`, `Placebo`, `FFEncoder`, `FFTool`,
   `Frames`, `NativeLog`). The shared side only sees `org.watermedia.internal.ffmpeg`
   interfaces: `Ffmpeg`, `Decoder`, `DecoderHost`, `Frame`, `FrameSource`, `Scaler`, `Pixels`,
   `Supports`, and the records in `Types`. No bytedeco type appears in a signature the shared
   loader loads.

4. **JavaCPP is pointed at WaterMedia's natives inside a property window.**
   `FFmpeg.boot` sets `org.bytedeco.javacpp.platform.preloadpath` (the verified install directory
   plus the extracted JavaCPP package), `org.bytedeco.javacpp.pathsFirst=true` and prepends
   `java.library.path`, initializes every binding class that loads a native library, then restores
   all three properties. JavaCPP snapshots them per class loader and only loads a native library
   once, so later binding classes reuse the loaded library and other mods' lookups are untouched.

5. **JavaCPP's own native ships with WaterMedia.** `jnijavacpp` is what defines `Pointer`; the
   release jar now carries the platform package for every supported platform instead of relying on
   another mod, or on a cache entry, providing it.

## Files

| File | Change |
| --- | --- |
| `src/main/java/org/watermedia/internal/ffmpeg/Backend.java` | New: resource extraction, isolated loader creation, shared-class-path ownership check |
| `src/main/java/org/watermedia/internal/ffmpeg/IsolatedLoader.java` | New: parent-last for `org.bytedeco.*`/`org.watermedia.ffmpeg.*`, own-first resources |
| `src/main/java/org/watermedia/internal/ffmpeg/{Ffmpeg,Decoder,DecoderHost,Frame,FrameSource,Scaler,Pixels,Supports,Types}.java` | New: the binding-free boundary |
| `src/main/java/org/watermedia/ffmpeg/FFmpeg.java` | New: binding root, boot/probe/TLS, native window, encoder/decoder/scaler factories, build banner |
| `src/main/java/org/watermedia/ffmpeg/Frames.java` | New: `sws` scaling/conversion, hardware download, colorimetry mapping (moved out of `FFMediaPlayer`) |
| `src/main/java/org/watermedia/ffmpeg/NativeLog.java` | Moved out of `CodecsAPI`: the log callback is a bytedeco subclass |
| `src/main/java/org/watermedia/ffmpeg/{FFDecoder,FrameQueue,PacketQueue,Placebo,FFEncoder,FFTool}.java` | Moved from `api.codecs.decoders`/`api.codecs.encoders`/`tools`; same code, now implementing the boundary |
| `src/main/java/org/watermedia/api/codecs/CodecsAPI.java` | Boots through `Backend`/`Ffmpeg`; encoders through the boundary |
| `src/main/java/org/watermedia/api/player/FFMediaPlayer.java` | No bytedeco types: frames are `Frame`s, conversion is `Scaler`, audio is a `ByteBuffer`, colorimetry comes with the frame |
| `src/main/java/org/watermedia/api/player/VKEngine.java` | The FFmpeg Vulkan-interop code (device context, twin devices, image import, libplacebo) is gone; CPU uploads and host imports stay |
| `src/main/java/org/watermedia/api/player/{Colorimetry,SFXEngine,PlayerAPI}.java` | `Colorimetry` and its `guess` factory are public (they cross the boundary); `HeadlessSFXEngine` joins the sealed permits; `PlayerAPI.headlessSfxEngine()` |
| `src/main/java/org/watermedia/api/player/HeadlessSFXEngine.java` | New: records the PCM a player pushes, for headless checks |
| `src/main/java/org/watermedia/bootstrap/AppBootstrap.java` | The standalone launcher extracts the embedded bindings and puts them on the child JVM's class path, so the app keeps one loader |
| `build.gradle` | `embeddedBindings`/`embeddedNatives` configurations and the `embeddedBindings` task; `jar` embeds the resources instead of merging `include` |
| `src/test/java/org/watermedia/ffmpeg/*` | The decoder tests moved next to the class (they read package-private state) |
| `src/test/java/org/watermedia/api/player/VKEngineTest.java` | The decoded-frame and libplacebo suites are gone with the code they tested |
| `src/test/java/org/watermedia/bootstrap/app/render/vulkan/VulkanRenderBackendTest.java` | Asserts the player never samples a native surface |
| `scripts/conflict-harness/` | New: reproduces the conflict (foreign 8.1.2 first) and records the acceptance evidence |

## Behavior notes

* **Vulkan in-place decoding is gone.** The FFmpeg device context, the twin device and the image
  import lived inside `VKEngine`, which the shared loader must load (it is a `GFXEngine`
  subclass of the public API), so they could not move with the bindings. Frames now always come
  down to RAM (`av_hwframe_transfer_data`), including CUDA/D3D11VA/VAAPI/VideoToolbox ones, and
  upload through the existing plane path. `MediaPlayer.hwAccel()` still reports the accelerator
  the decoder uses; `CodecsAPI.vulkanDecode()` turns into a build-capability probe only and the
  Vulkan engine's own shaders still convert YUV on the GPU.
* **Two FFmpeg stacks coexist.** WaterMedia's 9.0.2 lives in its loader, the other mod's 8.1.2
  stays on the shared class path and keeps working — the harness exports media with both in one
  JVM.
* **Error codes.** The moved classes keep the `wm_err` discipline: their codes sit in the codecs
  range (4000–7999), and the boot/loader sites have their own (`4030`–`4045`).
* **Fallback.** When the isolated bindings cannot be built (no code source, missing resources) the
  backend logs the failure and `CodecsAPI.ffmpegError()` reports it; the pure-Java image codecs
  keep working, so the game starts without video instead of dying.

## Verifying

```
FOREIGN=1 bash scripts/conflict-harness/run.sh [fixture.mp4] [https-url]   # another mod's 8.1.2 first
FOREIGN=0 bash scripts/conflict-harness/run.sh                            # WaterMedia alone
```

The harness builds the foreign jar from the FFmpeg 8.1.2 packages, puts it **before**
`watermedia.jar`, starts WaterMedia, plays a fixture (video frames and PCM are counted by
`HeadlessGFXEngine`/`HeadlessSFXEngine`), and lets the foreign build remux the same media. It
prints `HARNESS_OK` and the acceptance report.

In a game instance the equivalent check is the log:

```
FFmpeg bindings isolated in their own class loader: […\bytedeco\9.0.2-1.5.14\…]
• avformat:   63.1.102
FFMPEG started, running version 9.0.2
```

and a bilibili/HLS URL playing with picture and sound while the other mod keeps recording.

## Acceptance record

Both runs below use `build/libs/watermedia-3.0.4.jar` with a jar that provides the unrelocated
FFmpeg 8.1.2 classes and natives first on the class path (`FOREIGN=1`), or no FFmpeg at all
(`FOREIGN=0`).

### Another mod's FFmpeg first (`FOREIGN=1`)

```
classpath: 31 entries; foreign jar first: True
[main/DEBUG] [watermedia]: FFmpeg bindings isolated in their own class loader:
    […\tmp\bytedeco\9.0.2-1.5.14\javacpp-1.5.14.jar, …\tmp\bytedeco\9.0.2-1.5.14\ffmpeg-9.0.2-1.5.14.jar]
[main/INFO]  [watermedia]: • avformat:   63.1.102
[main/INFO]  [watermedia]: • avcodec:    63.1.102
[main/INFO]  [watermedia]: • avutil:     61.1.102
[main/INFO]  [watermedia]: FFMPEG started, running version 9.0.2 under LGPL version 3 or later

=== CONFLICT HARNESS REPORT ===
1. classpath FFmpeg (foreign jar): 62.12.102 (8.1.2)
2. WaterMedia loaded: true, isolated FFmpeg: true, FFmpeg loaded: true, failure: no
   local file: status=PLAYING, time=99ms, duration=45221ms, fps=60.0, hwAccel=true,
               frames=5, audioBytes=229376, audioFormat=FLT/2ch/48000Hz, format=NV12 1920x1080
3. local playback: video frames and audio PCM reached the engines
4. foreign export: 8.1.2 remuxed 4833 packets from fixture.mp4 into export-812.mp4 (9486517 bytes)
   the export reads back: 9468973 bytes
   remote source: status=PLAYING, time=121ms, duration=5758ms, fps=30.0, hwAccel=true,
                  frames=5, audioBytes=221184, audioFormat=FLT/2ch/44100Hz, format=NV12 1920x1080
5. remote playback (https://download.samplelib.com/mp4/sample-5s.mp4): video frames and audio PCM reached the engines

HARNESS_OK
```

* **acceptance 1** — the class path held 8.1.2 first, WaterMedia still reported `avformat: 63.1.102`
  and `FFMPEG started, running version 9.0.2`, and both a local file and an HTTPS source produced
  picture (`frames`, `NV12 1920x1080`) and sound (`audioBytes`, `FLT/2ch`).
* **acceptance 2** — the foreign 8.1.2 kept working in the same JVM: it remuxed the fixture and read
  its own export back.
* **acceptance 3** — the export is a valid MP4 that the same FFmpeg reads again
  (`export-812-roundtrip.mp4`, 9 468 973 bytes).
* **acceptance 4** — no `UnsatisfiedLinkError` and no duplicate-class warning: the shared class path
  holds one `org.bytedeco` (the foreign one) and `watermedia.jar` holds none, the isolated loader
  holds WaterMedia's.

### WaterMedia alone (`FOREIGN=0`)

```
classpath: 30 entries; foreign jar first: False
[main/DEBUG] [watermedia]: FFmpeg bindings isolated in their own class loader: […]
[main/INFO]  [watermedia]: • avformat:   63.1.102
[main/INFO]  [watermedia]: FFMPEG started, running version 9.0.2 under LGPL version 3 or later

=== CONFLICT HARNESS REPORT ===
1. classpath FFmpeg: none, WaterMedia runs alone
2. WaterMedia loaded: true, isolated FFmpeg: true, FFmpeg loaded: true, failure: no
   local file: status=PLAYING, time=99ms, duration=45221ms, fps=60.0, hwAccel=true,
               frames=5, audioBytes=229376, audioFormat=FLT/2ch/48000Hz, format=NV12 1920x1080
3. local playback: video frames and audio PCM reached the engines
4. foreign export: skipped, no foreign FFmpeg on the class path
5. remote playback: skipped, no URL was given

HARNESS_OK
```

The project's own suite (`./gradlew :test`, 1 361 tests) passes on the same build, including the
FFmpeg decode/encode/transcode suites, the TLS probe (which asserts the patched transport options
reach `av_opt_find`), the network suites and the Vulkan render tests.

## Limits

* The standalone application (`org.watermedia.bootstrap.app`) keeps loading the bindings on its own
  class path: `AppBootstrap` extracts them and adds them to the child JVM's `-cp`, and the backend
  notices the bindings there are WaterMedia's own and skips isolation. `SystemInfo` and
  `FFTranscoder` therefore still link bytedeco there; they are unreachable from the mod path.
* Two FFmpeg builds live in the process when another mod ships one, so both stay resident (about
  30 MB of DLLs each for a full LGPL build).

