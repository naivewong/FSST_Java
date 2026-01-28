package org.fsst;

import java.util.Arrays;
import java.nio.ByteBuffer;

public class FsstDecoder {
    public static final int FSST_CODE_MAX = 255;

    public final byte[] len = new byte[256];
    public final long[] symbol = new long[256];
    public boolean zeroTerminated = false;
    public int terminator = 255; // Dynamic terminator/escape byte
    public int suffixLim = 255;

    public FsstDecoder(byte[] buf) {
        // [4 byte version][1 byte suffixLim][1 byte terminator][1 byte unused][1 byte endian][1 byte zeroTerminated][8 byte lenHisto]
        this.suffixLim = buf[4] & 0xFF;
        this.terminator = buf[5] & 0xFF;
        this.zeroTerminated = buf[8] == 1;
        
        int[] lenHisto = new int[8];
        for (int i = 0; i < 8; i++) lenHisto[i] = buf[9 + i] & 0xFF;

        reconstructLen(lenHisto);

        int pos = 17;
        for (int i = 0; i < 256; i++) {
            int l = len[i] & 0xFF;
            if (l > 0) {
                long s = 0;
                for (int j = 0; j < l; j++) {
                    s |= ((long) (buf[pos++] & 0xFF)) << (j * 8);
                }
                this.symbol[i] = s;
            }
        }
    }

    private void reconstructLen(int[] lenHisto) {
        Arrays.fill(len, (byte) 0);
        int idx = 0;
        if (zeroTerminated) {
            if (idx == terminator) idx++;
            idx++; // code 0 remains len 0
        }
        
        // Order: len 2, 3, 4, 5, 6, 7, 8, then 1
        for (int l = 2; l <= 8; l++) {
            int count = lenHisto[l - 1];
            for (int i = 0; i < count; i++) {
                if (idx == terminator) idx++;
                len[idx++] = (byte) l;
            }
        }
        int count1 = lenHisto[0];
        for (int i = 0; i < count1; i++) {
            if (idx == terminator) idx++;
            len[idx++] = (byte) 1;
        }
    }

    public FsstDecoder(ByteBuffer in) {
        byte[] header = new byte[17];
        in.get(header);
        this.suffixLim = header[4] & 0xFF;
        this.terminator = header[5] & 0xFF;
        this.zeroTerminated = header[8] == 1;

        int[] lenHisto = new int[8];
        for (int i = 0; i < 8; i++) lenHisto[i] = header[9 + i] & 0xFF;

        reconstructLen(lenHisto);

        for (int i = 0; i < 256; i++) {
            int l = len[i] & 0xFF;
            if (l > 0) {
                long s = 0;
                for (int j = 0; j < l; j++) {
                    s |= ((long) (in.get() & 0xFF)) << (j * 8);
                }
                this.symbol[i] = s;
            }
        }
    }

    public FsstDecoder() {
    }

    public int decompress(byte[] strIn, int inOffset, int inLen, byte[] strOut, int outOffset, int outLen) {
        int posIn = inOffset;
        int posOut = outOffset;
        int endIn = inOffset + inLen;
        int endOut = outOffset + outLen;

        while (posIn < endIn) {
            int code = strIn[posIn++] & 0xFF;
            if (code != terminator) {
                int symbolLen = len[code] & 0xFF;
                if (posOut + symbolLen > endOut) {
                    // Truncate if output buffer is too small
                    symbolLen = endOut - posOut;
                }
                long s = symbol[code];
                for (int i = 0; i < symbolLen; i++) {
                    strOut[posOut++] = (byte) ((s >> (i * 8)) & 0xFF);
                }
            } else {
                // Escape byte
                if (posIn < endIn) {
                    if (posOut < endOut) {
                        strOut[posOut++] = strIn[posIn++];
                    } else {
                        posIn++; // skip
                    }
                }
            }
        }

        if (zeroTerminated && posOut < endOut) {
            strOut[posOut] = 0;
        }

        return posOut - outOffset;
    }

    public byte[] exportDecoder() {
        // Re-calculate lenHisto for export
        int[] lenHisto = new int[8];
        int totalSymbolBytes = 0;
        for (int i = 0; i < 256; i++) {
            int l = len[i] & 0xFF;
            if (l >= 1 && l <= 8) {
                lenHisto[l - 1]++;
                totalSymbolBytes += l;
            }
        }

        byte[] buf = new byte[17 + totalSymbolBytes];
        buf[0] = 0x19; buf[1] = 0x02; buf[2] = 0x18; buf[3] = 0x00;
        buf[4] = (byte) suffixLim;
        buf[5] = (byte) terminator;
        buf[7] = 0x01;
        buf[8] = (byte) (zeroTerminated ? 1 : 0);
        for (int i = 0; i < 8; i++) buf[9 + i] = (byte) lenHisto[i];

        int pos = 17;
        for (int i = 0; i < 256; i++) {
            int l = len[i] & 0xFF;
            if (l > 0) {
                long s = symbol[i];
                for (int j = 0; j < l; j++) {
                    buf[pos++] = (byte) ((s >> (j * 8)) & 0xFF);
                }
            }
        }
        return buf;
    }

}
