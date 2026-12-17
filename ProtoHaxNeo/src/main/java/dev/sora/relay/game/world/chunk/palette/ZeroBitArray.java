package dev.sora.relay.game.world.chunk.palette;

/**
 * 0 bits-per-block storage: every one of the 4096 entries implicitly points at palette index 0.
 * Network sub-chunk storages with a single palette entry use header (0 &lt;&lt; 1) | runtime,
 * store no index words and no palette size (a single runtime id follows directly).
 */
public final class ZeroBitArray implements BitArray {

    private final int size;

    public ZeroBitArray(int size) {
        this.size = size;
    }

    @Override
    public void set(int index, int value) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("index " + index + " out of bounds for size " + size);
        }
        if (value != 0) {
            throw new IllegalArgumentException("ZeroBitArray can only store index 0, got " + value);
        }
    }

    @Override
    public int get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("index " + index + " out of bounds for size " + size);
        }
        return 0;
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public int[] getWords() {
        return new int[0];
    }

    @Override
    public BitArrayVersion getVersion() {
        return BitArrayVersion.V0;
    }

    @Override
    public BitArray copy() {
        return new ZeroBitArray(size);
    }
}
