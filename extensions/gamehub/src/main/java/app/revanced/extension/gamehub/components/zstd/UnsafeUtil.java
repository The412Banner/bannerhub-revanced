/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * BannerHub replacement for aircompressor 0.27's UnsafeUtil. The upstream
 * decoder addresses its buffers as (base object, absolute address) through
 * sun.misc.Unsafe; Android's Unsafe lacks parts of that API (the 5-argument
 * copyMemory, ARRAY_BYTE_BASE_OFFSET), so this class keeps the same call shape
 * but every "address" is a plain index into a byte[] (base offset 0) and every
 * access is an ordinary, bounds-checked little-endian array read/write. Only
 * heap byte[] buffers are supported (the vendored code only uses those).
 */
package app.revanced.extension.gamehub.components.zstd;

final class UnsafeUtil
{
    /** Arrays are addressed from index 0. */
    static final int ARRAY_BYTE_BASE_OFFSET = 0;

    static final ByteArrayMemory UNSAFE = new ByteArrayMemory();

    private UnsafeUtil() {}

    static final class ByteArrayMemory
    {
        private static byte[] a(Object base)
        {
            return (byte[]) base;
        }

        byte getByte(Object base, long address)
        {
            return a(base)[(int) address];
        }

        short getShort(Object base, long address)
        {
            byte[] b = a(base);
            int i = (int) address;
            return (short) ((b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8);
        }

        int getInt(Object base, long address)
        {
            byte[] b = a(base);
            int i = (int) address;
            return (b[i] & 0xFF)
                    | (b[i + 1] & 0xFF) << 8
                    | (b[i + 2] & 0xFF) << 16
                    | (b[i + 3] & 0xFF) << 24;
        }

        long getLong(Object base, long address)
        {
            byte[] b = a(base);
            int i = (int) address;
            return (b[i] & 0xFFL)
                    | (b[i + 1] & 0xFFL) << 8
                    | (b[i + 2] & 0xFFL) << 16
                    | (b[i + 3] & 0xFFL) << 24
                    | (b[i + 4] & 0xFFL) << 32
                    | (b[i + 5] & 0xFFL) << 40
                    | (b[i + 6] & 0xFFL) << 48
                    | (b[i + 7] & 0xFFL) << 56;
        }

        void putByte(Object base, long address, byte value)
        {
            a(base)[(int) address] = value;
        }

        void putShort(Object base, long address, short value)
        {
            byte[] b = a(base);
            int i = (int) address;
            b[i] = (byte) value;
            b[i + 1] = (byte) (value >>> 8);
        }

        void putInt(Object base, long address, int value)
        {
            byte[] b = a(base);
            int i = (int) address;
            b[i] = (byte) value;
            b[i + 1] = (byte) (value >>> 8);
            b[i + 2] = (byte) (value >>> 16);
            b[i + 3] = (byte) (value >>> 24);
        }

        void putLong(Object base, long address, long value)
        {
            byte[] b = a(base);
            int i = (int) address;
            for (int k = 0; k < 8; k++) {
                b[i + k] = (byte) (value >>> (k * 8));
            }
        }

        void copyMemory(Object srcBase, long srcAddress, Object destBase, long destAddress, long bytes)
        {
            System.arraycopy(a(srcBase), (int) srcAddress, a(destBase), (int) destAddress, (int) bytes);
        }
    }
}
