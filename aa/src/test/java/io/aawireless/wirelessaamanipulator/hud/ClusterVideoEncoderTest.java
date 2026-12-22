package io.aawireless.wirelessaamanipulator.hud;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaFormat;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ClusterVideoEncoderTest {
    @Test public void missingOrWrongSizeFrameNeverReplaysOldPixels() {
        int[] frame = {1, 2, 3, 4};
        ClusterVideoEncoder.readFrame(null, frame, 2, 2);
        assertArrayEquals(new int[4], frame);
        frame[1] = 7;
        ClusterVideoEncoder.readFrame(mock(Bitmap.class), frame, 2, 2);
        assertArrayEquals(new int[4], frame);
    }

    @Test public void failedCodecStartReleasesExactlyOnce() throws Exception {
        MediaCodec codec = mock(MediaCodec.class);
        MediaFormat format = mock(MediaFormat.class);
        doThrow(new IllegalStateException("start failed")).when(codec).start();
        try (var formats = mockStatic(MediaFormat.class); var codecs = mockStatic(MediaCodec.class)) {
            formats.when(() -> MediaFormat.createVideoFormat(anyString(), anyInt(), anyInt())).thenReturn(format);
            codecs.when(() -> MediaCodec.createEncoderByType(anyString())).thenReturn(codec);
            ClusterVideoEncoder encoder = new ClusterVideoEncoder(320, 160, 10, 500000, 1, null, null);
            assertThrows(IllegalStateException.class, encoder::start);
            encoder.stop();
            verify(codec, times(1)).release();
        }
    }
}
