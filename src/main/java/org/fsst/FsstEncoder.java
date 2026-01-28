package org.fsst;

import java.util.*;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

public class FsstEncoder {
    public static final int FSST_CODE_MAX = 255;
    public static final int FSST_CODE_MASK = 255;
    public static final int FSST_CODE_BASE = 0; // In Java version we'll just use 0-254
    public static final int FSST_HASH_LOG2SIZE = 10;
    public static final int FSST_HASH_SIZE = 1 << FSST_HASH_LOG2SIZE;

    static class Symbol {
        long val; // 8 bytes
        int len;
        int code;

        Symbol(long val, int len) {
            this.val = val;
            this.len = len;
            this.code = -1;
        }

        Symbol(ByteBuffer b, int offset, int length) {
            this.val = 0;
            this.len = Math.min(8, length);
            for (int i = 0; i < this.len; i++) {
                this.val |= ((long) (b.get(offset + i) & 0xFF)) << (i * 8);
            }
        }

        long getVal(int len) {
            long mask = -1L >>> (64 - 8 * len);
            return val & mask;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Symbol)) return false;
            Symbol symbol = (Symbol) o;
            return len == symbol.len && getVal(len) == symbol.getVal(len);
        }

        @Override
        public int hashCode() {
            long v = getVal(Math.min(len, 3));
            return (int) (((v * 2971215073L) ^ ((v * 2971215073L) >>> 15)));
        }
    }
    
    static class Counters {
        static final int MAX = 256;
        final long[] count1 = new long[MAX];
        final long[][] count2 = new long[MAX][MAX];
        final long[] escapedCount = new long[256];
    
        void clear() {
            Arrays.fill(count1, 0);
            for (int i = 0; i < MAX; i++) Arrays.fill(count2[i], 0);
            Arrays.fill(escapedCount, 0);
        }
    
        /**
         * Counts symbols and calculates actual gain.
         * Returns gain: matchedLen - 1 for matches, -1 for escapes.
         */
        long count(FsstEncoder encoder, ByteBuffer buf, int[] outLen) {
            int len = buf.remaining();
            int start = buf.position();
            int pos = 0;
            int prevCode = -1;
            long gain = 0;
            while (pos < len) {
                int code = encoder.findBestSymbol(buf, start + pos, start + len, outLen);
                int bestLen = outLen[0];
                int countCode = code;
                if (code == -1) {
                    countCode = encoder.terminator;
                    bestLen = 1;
                    escapedCount[buf.get(start + pos) & 0xFF]++;
                    gain -= 1; 
                } else {
                    gain += (bestLen - 1); 
                }
                        
                count1[countCode]++;
                if (prevCode != -1) {
                    count2[prevCode][countCode]++;
                }
                prevCode = countCode;
                pos += bestLen;
            }
            return gain;
        }
    }
    
    private Symbol[] symbols = new Symbol[256];
    private int nSymbols = 0;
    private int suffixLim = 255;
    private int terminator = 255;
    private boolean zeroTerminated = false;
    private int[] lenHisto = new int[8];

    // Lookup tables for fast compression
    private int[] byteCodes = new int[256];
    private int[] shortCodes = new int[65536];
    private Symbol[] hashTab = new Symbol[FSST_HASH_SIZE];

    public FsstEncoder(boolean zeroTerminated) {
        this.zeroTerminated = zeroTerminated;
        clear();
    }

    public FsstEncoder() {
        this(false);
    }

    private void clear() {
        nSymbols = 0;
        suffixLim = 256; 
        Arrays.fill(byteCodes, 511);
        Arrays.fill(shortCodes, 511);
        Arrays.fill(hashTab, null);
        Arrays.fill(symbols, null);
        Arrays.fill(lenHisto, 0);
    }

    public static FsstEncoder train(List<ByteBuffer> strings, boolean zeroTerminated) {
        FsstEncoder encoder = new FsstEncoder(zeroTerminated);
        encoder.optimize(strings);
        return encoder;
    }

    public static FsstEncoder train(List<ByteBuffer> strings) {
        return train(strings, false);
    }

    private void optimize(List<ByteBuffer> strings) {
        clear();

        // 1. Sampling and Terminator Selection
        List<ByteBuffer> sample = new ArrayList<>();
        long actualSampleSize = 0;
        long targetSampleSize = 32768; 
        Random rng = new Random(42);

        if (strings.size() > 0) {
            Set<Integer> pickedIndices = new HashSet<>();
            for (int i = 0; i < Math.min(strings.size(), 2000); i++) {
                int idx = rng.nextInt(strings.size());
                if (pickedIndices.add(idx)) {
                    ByteBuffer b = strings.get(idx);
                    sample.add(b);
                    actualSampleSize += b.remaining();
                    if (actualSampleSize >= targetSampleSize) break;
                }
            }
        }

        if (zeroTerminated) {
            terminator = 0;
        } else {
            long[] byteHisto = new long[256];
            for (ByteBuffer b : sample) {
                int start = b.position();
                int len = b.remaining();
                for (int i = 0; i < len; i++) byteHisto[b.get(start + i) & 0xFF]++;
            }
            long minFreq = Long.MAX_VALUE;
            for (int i = 0; i < 256; i++) {
                if (byteHisto[i] < minFreq) {
                    minFreq = byteHisto[i];
                    terminator = i;
                }
            }
        }

        // Initial symbols: all 256 single bytes
        for (int i = 0; i < 256; i++) {
            addSymbol(new Symbol((long) i, 1));
        }
        finalizeEncoder();

        int[] outLen = new int[1];
        Counters ctr = new Counters();
        
        long bestGain = Long.MIN_VALUE;
        Symbol[] bestSymbols = new Symbol[256];
        int bestSuffixLim = 255;
        int bestTerminator = terminator;

        // 5 Rounds: sampleFrac = 8, 38, 68, 98, 128 (Total 5 iterations)
        for (int sampleFrac = 8; true; sampleFrac += 30) {
            ctr.clear();
            long currentRoundGain = 0;
            for (int i = 0; i < sample.size(); i++) {
                // Work reduction: skip part of sample in early rounds
                if (sampleFrac < 128 && (1 + (rng.nextInt(128))) > sampleFrac) continue;
                currentRoundGain += ctr.count(this, sample.get(i), outLen);
            }

            // Track best solution
            if (currentRoundGain >= bestGain) {
                bestGain = currentRoundGain;
                System.arraycopy(symbols, 0, bestSymbols, 0, 256);
                bestSuffixLim = suffixLim;
                bestTerminator = terminator;
            }

            if (sampleFrac >= 128) break;

            // Build next symbol table based on current counters
            Map<Symbol, Long> candidateGains = new HashMap<>();

            // 1. Current symbols gain
            for (int i = 0; i < 256; i++) {
                Symbol s = symbols[i];
                if (s == null) continue;
                long count = ctr.count1[i];
                if (count > 0) {
                    long weight = (s.len == 1) ? 8L : 1L;
                    long gain = (s.len == 1) ? count * weight : (long) (s.len - 1) * count;
                    candidateGains.put(s, gain);
                }
            }

            // 2. Escape gain
            for (int b = 0; b < 256; b++) {
                long count = ctr.escapedCount[b];
                if (count > 0) {
                    candidateGains.put(new Symbol((long) b, 1), count * 8L);
                }
            }

            // 3. New symbols from code pairs
            long minGain = (5L * sampleFrac) / 128L; 
            for (int i = 0; i < 256; i++) {
                if (ctr.count1[i] == 0) continue;
                for (int j = 0; j < 256; j++) {
                    long pairCount = ctr.count2[i][j];
                    if (pairCount <= 0 || pairCount < minGain) continue;

                    Symbol s1 = symbols[i];
                    Symbol s2 = symbols[j];
                    if (s1 == null || s2 == null) continue;

                    if (containsTerminator(s1) || containsTerminator(s2)) continue;

                    if (s1.len + s2.len <= 8) {
                        long val = s1.val | (s2.val << (s1.len * 8));
                        Symbol combined = new Symbol(val, s1.len + s2.len);
                        long gain = (long) (combined.len - 1) * pairCount;
                        candidateGains.put(combined, candidateGains.getOrDefault(combined, 0L) + gain);
                    }
                }
            }

            List<Map.Entry<Symbol, Long>> sorted = new ArrayList<>(candidateGains.entrySet());
            sorted.sort((e1, e2) -> {
                int cmp = Long.compare(e2.getValue(), e1.getValue());
                if (cmp != 0) return cmp;
                return Long.compare(e1.getKey().val, e2.getKey().val);
            });

            clear();
            int picked = 0;
            Set<Symbol> added = new HashSet<>();
            for (Map.Entry<Symbol, Long> entry : sorted) {
                if (picked >= 254) break;
                Symbol s = entry.getKey();
                if (added.add(s)) {
                    addSymbol(s);
                    picked++;
                }
            }
            finalizeEncoder();
        }

        // Restore best solution
        this.symbols = bestSymbols;
        this.suffixLim = bestSuffixLim;
        this.terminator = bestTerminator;
        finalizeEncoder(); 
    }

    private boolean containsTerminator(Symbol s) {
        for (int k = 0; k < s.len; k++) {
            if (((s.val >>> (k * 8)) & 0xFF) == terminator) return true;
        }
        return false;
    }

    /**
     * Finds the best matching symbol for the current position in the input string.
     * Reusable logic for both training and compression.
     */
    private int findBestSymbol(ByteBuffer str, int pos, int end, int[] outLen) {
        int bestCode = -1;
        int bestLen = 0;

        // Optimization from C++: Try Short Codes first
        if (pos + 2 <= end) {
            int val = ((str.get(pos) & 0xFF) | ((str.get(pos + 1) & 0xFF) << 8));
            int code = shortCodes[val];
            if (code < suffixLim) {
                outLen[0] = 2;
                return code;
            }
            if (code < 511) {
                bestCode = code;
                bestLen = symbols[code].len;
            }
        }

        // 1. Try Hash Table (3-8 bytes)
        if (pos + 3 <= end) {
            Symbol target = new Symbol(str, pos, Math.min(8, end - pos));
            int h = target.hashCode() & (FSST_HASH_SIZE - 1);
            // Lossy Hash: Check only one slot
            Symbol s = hashTab[h];
            if (s != null && s.len <= (end - pos) && s.getVal(s.len) == target.getVal(s.len)) {
                if (s.len > bestLen) {
                    bestLen = s.len;
                    bestCode = s.code;
                }
            }
        }

        // 2. Try Byte Codes (1 byte) if we haven't found anything better
        if (bestLen < 1) {
            int val = str.get(pos) & 0xFF;
            int code = byteCodes[val];
            if (code < 511) {
                bestCode = code;
                bestLen = 1;
            }
        }
        outLen[0] = bestLen;
        return bestCode;
    }

    private void addSymbol(Symbol s) {
        if (nSymbols < 254) {
            s.code = nSymbols;
            symbols[nSymbols++] = s;
        }
    }

    private void finalizeEncoder() {
        // Reorder symbols by length: 2..8, then 1.
        List<Symbol>[] byLen = new List[8];
        for (int i = 0; i < byLen.length; i++) byLen[i] = new ArrayList<>();
        
        Arrays.fill(lenHisto, 0);
        for (int i = 0; i < 256; i++) {
            Symbol s = symbols[i];
            if (s != null && s.len >= 1 && s.len <= 8) {
                byLen[s.len - 1].add(s);
                lenHisto[s.len - 1]++;
            }
        }

        List<Symbol> len2Symbols = byLen[1];
        List<Symbol> len3to8Symbols = new ArrayList<>();
        for (int l = 3; l <= 8; l++) len3to8Symbols.addAll(byLen[l - 1]);

        List<Symbol> noSuffixLen2 = new ArrayList<>();
        List<Symbol> hasSuffixLen2 = new ArrayList<>();

        for (Symbol s2 : len2Symbols) {
            boolean hasSuffix = false;
            long val2 = s2.val & 0xFFFFL;
            for (Symbol sLong : len3to8Symbols) {
                if ((sLong.val & 0xFFFFL) == val2) {
                    hasSuffix = true;
                    break;
                }
            }
            if (hasSuffix) hasSuffixLen2.add(s2);
            else noSuffixLen2.add(s2);
        }

        Symbol[] nextSymbols = new Symbol[256];
        int idx = 0;
        // If zeroTerminated, code 0 is reserved for "" (empty)
        if (zeroTerminated) {
            if (idx == terminator) idx++;
            idx++; // skip code 0
        }

        for (Symbol s : noSuffixLen2) {
            if (idx == terminator) idx++;
            s.code = idx;
            nextSymbols[idx++] = s;
        }
        suffixLim = idx;

        for (Symbol s : hasSuffixLen2) {
            if (idx == terminator) idx++;
            s.code = idx;
            nextSymbols[idx++] = s;
        }

        for (int len = 3; len <= 8; len++) {
            for (Symbol s : byLen[len - 1]) {
                if (idx == terminator) idx++;
                s.code = idx;
                nextSymbols[idx++] = s;
            }
        }
        
        for (Symbol s : byLen[0]) {
            if (idx == terminator) idx++;
            s.code = idx;
            nextSymbols[idx++] = s;
        }
        this.symbols = nextSymbols;
        nSymbols = idx;

        // Build fast lookup tables for encoder
        Arrays.fill(byteCodes, 511);
        Arrays.fill(shortCodes, 511);
        Arrays.fill(hashTab, null);

        for (int i = 0; i < 256; i++) {
            Symbol s = symbols[i];
            if (s == null) continue;
            if (s.len == 1) {
                byteCodes[(int) (s.val & 0xFF)] = i;
            } else if (s.len == 2) {
                shortCodes[(int) (s.val & 0xFFFF)] = i;
            } else {
                // Lossy Hash: No probing, just one slot
                int h = s.hashCode() & (FSST_HASH_SIZE - 1);
                if (hashTab[h] == null) hashTab[h] = s;
            }
        }
        
        for (int i = 0; i < 65536; i++) {
            if (shortCodes[i] == 511) {
                shortCodes[i] = byteCodes[i & 0xFF];
            }
        }
    }



    /**
     * 将符号表编码进 byte 数组，以便 FsstDecoder 使用
     */
    public byte[] export() {
        byte[] buf = new byte[17 + 256 * 8]; // 17 byte header
        // Header
        buf[0] = 0x19; buf[1] = 0x02; buf[2] = 0x18; buf[3] = 0x00;
        buf[4] = (byte) suffixLim;
        buf[5] = (byte) terminator;
        buf[6] = (byte) 0; 
        buf[7] = 0x01; // Endian
        buf[8] = (byte) (zeroTerminated ? 1 : 0);
        for (int i = 0; i < 8; i++) buf[9 + i] = (byte) lenHisto[i];
        
        int pos = 17;
        for (int i = 0; i < 256; i++) {
            if (symbols[i] != null) {
                long s = symbols[i].val;
                for (int j = 0; j < symbols[i].len; j++) {
                    buf[pos++] = (byte) ((s >> (j * 8)) & 0xFF);
                }
            }
        }
        byte[] result = new byte[pos];
        System.arraycopy(buf, 0, result, 0, pos);
        return result;
    }

    public void export(OutputStream out) throws IOException {
        byte[] header = new byte[17];
        header[0] = 0x19; header[1] = 0x02; header[2] = 0x18; header[3] = 0x00;
        header[4] = (byte) suffixLim;
        header[5] = (byte) terminator;
        header[6] = (byte) 0;
        header[7] = 0x01;
        header[8] = (byte) (zeroTerminated ? 1 : 0);
        for (int i = 0; i < 8; i++) header[9 + i] = (byte) lenHisto[i];
        out.write(header);

        for (int i = 0; i < 256; i++) {
            if (symbols[i] != null) {
                long s = symbols[i].val;
                for (int j = 0; j < symbols[i].len; j++) {
                    out.write((byte) ((s >> (j * 8)) & 0xFF));
                }
            }
        }
    }

    public FsstDecoder getDecoder() {
        return new FsstDecoder(export());
    }

    /**
     * 将压缩后的数据写入 byte 数组
     */
    public int compress(ByteBuffer in, byte[] strOut, int outOffset, int outLen) {
        int posIn = in.position();
        int posOut = outOffset;
        int endIn = in.limit();
        int endOut = outOffset + outLen;
        int[] outL = new int[1];

        while (posIn < endIn) {
            int bestCode = findBestSymbol(in, posIn, endIn, outL);
            int bestLen = outL[0];

            if (bestCode != -1) {
                if (posOut < endOut) {
                    strOut[posOut++] = (byte) bestCode;
                    posIn += bestLen;
                } else break;
            } else {
                // Escape using dynamic terminator
                if (posOut + 1 < endOut) {
                    strOut[posOut++] = (byte) terminator;
                    strOut[posOut++] = in.get(posIn++);
                } else break;
            }
        }
        in.position(posIn); // Advance position to match what was consumed
        return posOut - outOffset;
    }

    /**
     * 将压缩后的数据写入 OutputStream
     */
    public void compress(ByteBuffer in, OutputStream out) throws IOException {
        int posIn = in.position();
        int endIn = in.limit();
        int[] outL = new int[1];

        while (posIn < endIn) {
            int bestCode = findBestSymbol(in, posIn, endIn, outL);
            int bestLen = outL[0];

            if (bestCode != -1) {
                out.write(bestCode);
                posIn += bestLen;
            } else {
                // Escape
                out.write(terminator);
                out.write(in.get(posIn++));
            }
        }
        in.position(posIn);
    }
}
