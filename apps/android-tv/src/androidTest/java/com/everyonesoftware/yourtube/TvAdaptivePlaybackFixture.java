package com.everyonesoftware.yourtube;

import android.app.Instrumentation;
import android.net.Uri;
import android.util.Base64;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/** Offline, synthetic SegmentBase fixture loaded only by the test APK. */
@OptIn(markerClass = UnstableApi.class)
final class TvAdaptivePlaybackFixture implements AutoCloseable {
    private final Path directory;

    TvAdaptivePlaybackFixture(Instrumentation test) throws IOException {
        directory = Files.createTempDirectory(test.getTargetContext().getCacheDir().toPath(), "tv-adaptive-");
        try (var video = test.getContext().getAssets().open("video.mp4")) {
            Files.copy(video, directory.resolve("video.mp4"));
            copyTrack("lower.mp4", LOWER);
            copyTrack("audio.mp4", AUDIO);
            Files.write(directory.resolve("manifest.mpd"), MANIFEST.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException failure) {
            try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    DashMediaSource source() {
        return new DashMediaSource.Factory(FileDataSource::new).createMediaSource(
                MediaItem.fromUri(Uri.fromFile(directory.resolve("manifest.mpd").toFile())));
    }

    private void copyTrack(String file, String contents) throws IOException {
        try (var stream = new GZIPInputStream(new ByteArrayInputStream(Base64.decode(contents, Base64.DEFAULT)))) {
            Files.copy(stream, directory.resolve(file));
        }
    }

    @Override public void close() throws IOException {
        for (String file : new String[]{"video.mp4", "lower.mp4", "audio.mp4", "manifest.mpd"}) {
            Files.deleteIfExists(directory.resolve(file));
        }
        Files.delete(directory);
    }

    // High rendition is the TV's existing test asset. Low is its first frame scaled to 160x90
    // (block reduction for size), encoded for 18s at 24fps, H.264 Main, no B frames, 48-frame GOP.
    // Audio is 18s of synthetic 48kHz mono AAC silence. Both use fragmented MP4 with global sidx.
    // Gzip/base64 keeps these two test-only tracks self-contained without changing TV asset generation.
    private static final String LOWER = """
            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
            pjkIAcsL4Q9Wuv4DqJ5Uliw1AAA=
            """;
    private static final String AUDIO = """
            H4sIAAAAAAAAA+1ZzWsTQRR/s/loWkutJKUeckihigctDa3Bi5BjD7n5gcUP2GayJHQ3CTuTEAUlR0HBi/+Ef0MF
            BXvy5K2H9uBBr+If4ME3M5lmt24iCZJs4z7y8mZ+82bn4715s7MDAFmLP23WWOMmgAFCIhec5nYe8++dRqMNALbT
            rlLw0UFXCiJ/fSJ+rbP5IgwlAyt84K65j+lHfF+2GRvydImRkdslDx1aMzGRc2jwuO4dysyNKrVdXcIarbpX8w7m
            6Y5Zp3ZF6JCkU6tbmFhmju+h61ThWepWLE/3FluuneulPzO+Z6N8wTijHp06GsL8Y0gElvtdhUKFUSYSsW63ewUL
            4yhXiyuy8LnkBCKJSy/vf4ckpghOM2T2uMvBoyN7zjnz9BzzrOzJZzD/zD9dQqfc8OSvOe1KB2WOu1Lqnp81kNmi
            XIxs16lwPcI173SjiVyz2bS9la7XbCY6vf6ON0SjWWrKyvLhJbNtFbY28hv5TfRdeMtqtENOO9CbLD/N46TtA+mA
            KiTf+ulB+Kg68SMgTOMnuJ6kizhW1WNmcog+L12EC9yAWwqPi/K0ofQy3KLcP4vkNXeFTxoCfiLbRX1QFSOeKJM3
            DjrjifDC8qkXGpvFJXI5NxfxZBlNQgOWmlhJpSFLLR641EhHYXKpQW+pAcYl0hUmn/ZY/1ceEE5jfwmnwTY2fsKA
            cBqC0BIqntD2osLptH0sbDyl7QWCw6kw1ejhNF5VWBROQ8UDbJwYy8aJr5GNQ8gDtszkWFvm3AM451vmjJ2UzteW
            OeMnJQgOpwIfPZymvigsCqeh4gE2To1l44WdyMYhZDxQlgJsLD4cbo9s4wsf8c/4pWwcE/BjlHd1nSnLdEj6EcmZ
            k7GeJK/+RSyb8VeHyYQ1OHYsV9ydfOIo+/ckkubBRzGbqFu23rdQpOSRhuSnM0GpAw2pIz7S4lUNqRMh0tKChuQB
            QtDFHxpSLzpI6V0NqX0RaeW2hmQYFbS6piCMzK6+gzr+DTsdzsrTHAAA
            """;

    private static final String MANIFEST = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
                 profiles="urn:mpeg:dash:profile:isoff-on-demand:2011" mediaPresentationDuration="PT18S" minBufferTime="PT1.5S">
              <Period start="PT0S" duration="PT18S">
                <AdaptationSet mimeType="video/mp4" contentType="video" segmentAlignment="true" startWithSAP="1">
                  <Representation id="1" bandwidth="210000" codecs="avc1.4d400c" width="320" height="180">
                    <BaseURL>video.mp4</BaseURL>
                    <SegmentBase indexRange="774-921" indexRangeExact="true" timescale="12288">
                      <Initialization range="0-773" />
                    </SegmentBase>
                  </Representation>
                  <Representation id="2" bandwidth="7000" codecs="avc1.4d400c" width="160" height="90">
                    <BaseURL>lower.mp4</BaseURL>
                    <SegmentBase indexRange="772-919" indexRangeExact="true" timescale="12288">
                      <Initialization range="0-771" />
                    </SegmentBase>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio" segmentAlignment="true" startWithSAP="1">
                  <Representation id="3" bandwidth="32000" codecs="mp4a.40.2" audioSamplingRate="48000">
                    <AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="1" />
                    <BaseURL>audio.mp4</BaseURL>
                    <SegmentBase indexRange="728-875" indexRangeExact="true" timescale="48000">
                      <Initialization range="0-727" />
                    </SegmentBase>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
            """;
}
