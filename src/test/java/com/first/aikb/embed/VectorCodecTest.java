package com.first.aikb.embed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VectorCodecTest {

    @Test
    void denseCodecRoundTripsJsonStringLiteral() {
        DenseVectorCodec codec = new DenseVectorCodec();
        float[] expected = {0.25f, -1.5f, 3.0f};
        String encoded = codec.encode(expected);
        assertTrue(encoded.startsWith("\""));
        assertArrayEquals(expected, codec.decode(encoded, 3));
    }

    @Test
    void sparseCodecSkipsZeroesAndIgnoresOutOfRangeIndices() {
        SparseVectorCodec codec = new SparseVectorCodec();
        String encoded = codec.encode(new float[]{0, 0.5f, 0, -2});
        assertArrayEquals(new float[]{0, 0.5f, 0, -2}, codec.decode(encoded, 4));
        assertArrayEquals(new float[]{0, 0.5f}, codec.decode(encoded, 2));
    }

    @Test
    void denseCodecDegradesLegacySparseValueToEmptyVector() {
        assertArrayEquals(new float[]{0, 0}, new DenseVectorCodec().decode("{\"1\":0.5}", 2));
    }
}
