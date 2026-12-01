# Tuvora media3 engine: patch queue

Branch `nuvio-engine/1.11.0` (paradox-kush/media) = stock androidx/media tag **1.11.0** + the commits
below, oldest first. This is the list a merger diffs when an upstream sync touches media3 AARs
(NuvioMobile `Docs/UPSTREAM_MERGE_PLAYBOOK.md`, AAR / engine phase). Every AAR TV and Mobile ship is
built from one commit of this branch by `tuvora/build-aars.sh`, which stamps that commit into each
AAR and writes `MANIFEST.txt` (engine commit + sha256 per AAR).

Feeds: upstream Nuvio's engine branches on `github.com/halibiram/media`
(`nuvio-mobile-exo-engine` = what upstream NuvioMobile ships, `feature/nuvio-engine-config-api`,
`nuvio-tv-exo-engine`). Rule: carry upstream's patch unchanged where it applies; where 1.11.0
already does the job, keep stock and port only the missing part (said in the commit message).
Cherry-picks keep upstream authorship and the `(cherry picked from commit ...)` line.

Origin: **U** = upstream Nuvio (halibiram/media or its contributors), **F** = Tuvora fork-only.

## Engine set (2026-08)

| Commit | Origin | What / why | Tests |
|---|---|---|---|
| a236efbba0 | U (port of `feature/nuvio-engine-config-api` 1.8.0 set) | NuvioEngineConfig, native allocator + JNI arena, ByteBufferDataReader zero-copy, DV7->HEVC mapping, HLS AES-128 opt-out | NuvioEngineConfigTest, DefaultAllocatorTest, DefaultLoadControlTest |
| 451bb353de | F | DefaultAllocator returns native memory around reset() (allocator leak, low-memory kills on the Onn) | DefaultAllocatorTest |
| f308804024, bc3395655e, 350b29df6d | F | NUVIO_ENGINE.md, decoder build recipes (dav1d, IAMF on macOS bash 3.2) | n/a (docs) |
| 58e8248564, 891107e9f2 | F | ExoPlayer.releaseWithResult / clearVideoSurfaceWithResult / awaitReleaseWithResult: release acknowledgement for the TV clean playback pipeline | ExoPlayerTest (added cases) |

## Upstream sync 2026-12 (branch `nuvio-engine/1.11.0-sync-2026-12`)

Source: halibiram `nuvio-mobile-exo-engine` (the 12 extractor commits in upstream Mobile's
2026-11-22 AARs, 3e63c3ab8) plus three older upstream engine fixes.

| Commit | Upstream | What (user-visible bug) | Port | Tests |
|---|---|---|---|---|
| 384d2f53af | 359711b60f | MP4 with moov at the end: no seek per subtitle cue; empty tx3g cues do not stop open | conflict (Mp4Extractor: Guava imports, omit-sample-table guard, ITU-T T.35 order) + 1.11.0 API (first video track index) | Mp4ExtractorMoovAtEndTest, Mp4MuxLayoutTest (no acceptHeic mode in 1.11.0) |
| 05a3e71759 | 4dd1d98b9f | Sample chunks via calloc: posix_memalign exhausted the process map limit (SIGSEGV), native memory mode only | clean | none (JNI; device pass) |
| dfd3b5dd41 | 4a90183870 | EBML reader reset after unknown elements | clean | DefaultEbmlReaderTest |
| 7694f2f0ab | dd06860ad1 | MKV zlib-compressed samples (ContentCompAlgo 0): subtitles missing / file fails | clean | MatroskaZlibSampleDecompressorTest |
| 91d3717e7c | 183a7716fa | Truncated / zero-padded MKV tail ends cleanly instead of an error | clean | MatroskaTruncatedTailTest |
| 7a6684f774 | 17048fca97 | Nested SeekHead to find Cues (seeking works) | conflict (1.11.0 ID_TRACKS seek entry kept) + format double-publish guard | MatroskaNestedSeekHeadTest (+CueTrack in fixture) |
| c7ea35aafb | 7511d17682 | MKV Tracks after Clusters | **stock 1.11.0 already does this; tests only** + re-read Tracks keeps analysed Tracks | MatroskaTracksAfterClustersTest (2 end-to-end; isSeekable not asserted, see below) |
| acd1c7d22f | 361b06852b | Stale Dolby Vision config on SDR ignored | clean + 1.11.0 API (containerColorTransfer) | MatroskaStaleDolbyVisionTest |
| 1c8ce5adad | ae4b8a838e | HLG from HEVC alternative-transfer SEI (washed-out HLG) | conflict + 1.11.0 ColorInfo-always-present fill | HevcAlternativeTransferSeiTest |
| 78d4883e38 | 6b0e73a183 | DTS-HD MA / DTS:X detection in MKV | **reduced**: stock 1.11.0 already refines A_DTS from the first sample; kept upstream's sync-word helper for UHD (DTS:X P2) and zlib samples, made stock header parsing failure-tolerant, provisional format at end of input | MatroskaDtsDetectionTest |
| d1145a6a2c | 1e456af938 | Blu-ray HDMV TrueHD (0x83) + PGS (0x90) in TS | clean + 1.11.0 API (packetFinished / endOfInputReached split) | HdmvTrueHdReaderTest, HdmvPgsReaderTest |
| 8985250da7 | 7fa921a80a | BDAV 192-byte M2TS in TsExtractor + FileTypes `.m2ts` | clean | BdavM2tsExtractorTest, FileTypesTest |
| 2e758a6d2a | bdc085e0bc | Seekable MKV when the Cues tail is truncated / zero-padded | conflict (1.11.0 perTrackCues / MatroskaSeekMap; formats published on recovery) | MatroskaTruncatedTailTest |
| 89fc19286b | 87a95a878a | DtsReader guard for malformed ExSS / UHD frame size | clean + 1.11.0 API in test | BdavM2tsExtractorTest |
| ca4c2856d3 | d8a9c7f58f (ysosrs123, `feature/nuvio-engine-config-api`) | TrueHD: resync media time when a pre-syncframe buffer is dropped (audio ahead of video after a seek) | clean | none upstream (no encoded-buffer scaffolding in DefaultAudioSinkTest) |

Test result on this branch (JDK 21, Robolectric): `:lib-extractor:testDebugUnitTest` 5789 run, 0
failed, 2 skipped (stock); lib-common FileTypesTest + NuvioEngineConfigTest 25/0; lib-exoplayer
DefaultAudioSinkTest + DefaultAllocatorTest + DefaultLoadControlTest 194/0.

## Not carried, and why

- Upstream's 1.8.0 Tracks-after-Clusters and early DTS scanner mechanisms (`seekedForTracks`,
  `returnFromTracks`, `pendingFinishTracks`, `analyzePendingDtsTracksEarly`): stock 1.11.0 does the
  same job with its own code; stock is kept (prefer upstream = androidx here) and upstream's tests
  run against it.
- Seekable map when Tracks AND Cues both follow the Clusters: upstream's 1.8.0 port made it
  seekable; stock 1.11.0 reads Cues before Tracks and emits an unseekable map, and androidx's
  `sample_last_cluster.mkv` dump pins that. Playback works, seeking in such files does not.
  Revisit on the next stock bump.
- `halibiram/fix/mp4-out-of-band-text` 1.9.0 back-ports: already in stock 1.11.0.
- `halibiram/nuvio-tv-exo-engine` (real-time playback thread, AsyncAudioSink, off-heap read-ahead,
  passthrough AudioTrack seek reuse; 11-23..11-26): opt-in, not shipped in any upstream AAR yet.

## Tuvora tooling (this branch)

- `tuvora/build-aars.sh`: builds common, datasource(+okhttp), extractor, exoplayer, exoplayer-hls and
  the av1 / mpegh / iamf decoders from a clean tree, copies the FFmpeg decoder (NuvioTV
  `:ffmpeg-decoder-downmix`, recorded as an external input), stamps each AAR
  (`tuvora-engine-build.properties` at the AAR root and
  `androidx/media3/tuvora-engine/<artifact>.properties` in classes.jar) and writes `MANIFEST.txt`.
- `tuvora/fixtures/gen_app_format_fixtures.py`: the two tiny fixtures the apps' engine tests open
  (zlib-subtitle MKV, 192-byte BDAV M2TS).
