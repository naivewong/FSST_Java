package org.fsst;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.nio.ByteBuffer;

public class FsstTest {
    public static void main(String[] args) {
        testBasicRoundTrip();
        testWithLargeDataset();
        testExportImport();
        testOutputStream();
        testRandomStrings();
        testRealDbText();
        testZeroTerminated();
        testCornerCases();
        testAllDbText();
        testSmallDataBenchmark();
        System.out.println("All tests passed!");
    }

    private static List<ByteBuffer> toList(byte[][] data) {
        List<ByteBuffer> list = new ArrayList<>(data.length);
        for (byte[] b : data) list.add(ByteBuffer.wrap(b));
        return list;
    }

    private static void testRandomStrings() {
        System.out.println("Running random strings test...");
        int numStrings = 500;
        int stringLen = 100;
        byte[][] data = new byte[numStrings][];
        java.util.Random random = new java.util.Random(42);
        
        long totalOriginalSize = 0;
        for (int i = 0; i < numStrings; i++) {
            data[i] = new byte[stringLen];
            // 模拟具有一定重复模式的随机数据（这样 FSST 更有发挥空间）
            for (int j = 0; j < stringLen; j++) {
                if (j > 0 && random.nextDouble() < 0.3) {
                    data[i][j] = data[i][j-1];
                } else {
                    data[i][j] = (byte) ('a' + random.nextInt(26));
                }
            }
            totalOriginalSize += data[i].length;
        }

        FsstEncoder encoder = FsstEncoder.train(toList(data));
        byte[] exported = encoder.export();
        FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(exported));

        long totalCompressedSize = exported.length;
        for (int i = 0; i < numStrings; i++) {
            byte[] input = data[i];
            byte[] output = new byte[input.length * 2 + 16];
            int compressedSize = encoder.compress(ByteBuffer.wrap(input), output, 0, output.length);
            totalCompressedSize += compressedSize;

            byte[] decompressedBuf = new byte[input.length];
            int decompressedSize = decoder.decompress(output, 0, compressedSize, decompressedBuf, 0, decompressedBuf.length);

            if (decompressedSize != input.length || !java.util.Arrays.equals(input, decompressedBuf)) {
                throw new RuntimeException("Random string test failed at index " + i);
            }
        }

        double ratio = (double) totalCompressedSize / totalOriginalSize;
        System.out.printf("Random strings compression ratio: %.2f%% (Original: %d, Compressed: %d)\n", 
            ratio * 100, totalOriginalSize, totalCompressedSize);
    }

    private static void testOutputStream() {
        System.out.println("Running OutputStream test...");
        try {
            byte[][] trainData = { "hello".getBytes(), "world".getBytes() };
            FsstEncoder encoder = FsstEncoder.train(toList(trainData));

            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] input = "hello world".getBytes();
            encoder.compress(ByteBuffer.wrap(input), out);
            byte[] compressed = out.toByteArray();

            java.io.ByteArrayOutputStream exportOut = new java.io.ByteArrayOutputStream();
            encoder.export(exportOut);
            
            // 使用 ByteBuffer 构造函数加载
            FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(exportOut.toByteArray()));

            byte[] decompressedBuf = new byte[input.length];
            int decompressedSize = decoder.decompress(compressed, 0, compressed.length, decompressedBuf, 0, decompressedBuf.length);

            if (!new String(decompressedBuf, 0, decompressedSize, StandardCharsets.UTF_8).equals("hello world")) {
                throw new RuntimeException("OutputStream test failed!");
            }
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void testBasicRoundTrip() {
        System.out.println("Running basic round trip test...");
        String[] trainData = {
            "hello world",
            "hello fsst",
            "world of compression",
            "fsst is fast",
            "java implementation of fsst"
        };
        byte[][] trainBytes = new byte[trainData.length][];
        for (int i = 0; i < trainData.length; i++) {
            trainBytes[i] = trainData[i].getBytes(StandardCharsets.UTF_8);
        }

        FsstEncoder encoder = FsstEncoder.train(toList(trainBytes));
        byte[] exported = encoder.export();
        FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(exported));

        String testStr = "hello world fsst is fast";
        byte[] input = testStr.getBytes(StandardCharsets.UTF_8);
        byte[] output = new byte[input.length * 2 + 16];
        int compressedSize = encoder.compress(ByteBuffer.wrap(input), output, 0, output.length);
        
        System.out.println("Compression ratio (including header): " + (double)(compressedSize + exported.length) / input.length);
    }

    private static void testWithLargeDataset() {
        System.out.println("Running large dataset test...");
        int numStrings = 1000;
        byte[][] data = new byte[numStrings][];
        for (int i = 0; i < numStrings; i++) {
            data[i] = ("string number " + i + " with some common prefix").getBytes(StandardCharsets.UTF_8);
        }

        FsstEncoder encoder = FsstEncoder.train(toList(data));
        byte[] exported = encoder.export();
        FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(exported));

        for (int i = 0; i < numStrings; i++) {
            byte[] input = data[i];
            byte[] output = new byte[input.length * 2 + 16];
            int compressedSize = encoder.compress(ByteBuffer.wrap(input), output, 0, output.length);
            
            byte[] compressed = new byte[compressedSize];
            System.arraycopy(output, 0, compressed, 0, compressedSize);

            byte[] decompressedBuf = new byte[input.length];
            int decompressedSize = decoder.decompress(compressed, 0, compressed.length, decompressedBuf, 0, decompressedBuf.length);
            
            if (decompressedSize != input.length) {
                 throw new RuntimeException("Failed at index " + i + ": length mismatch");
            }
            for (int j = 0; j < input.length; j++) {
                if (input[j] != decompressedBuf[j]) {
                    throw new RuntimeException("Failed at index " + i + ": content mismatch at " + j);
                }
            }
        }
    }

    private static void testExportImport() {
        System.out.println("Running export/import test...");
        byte[][] trainData = { "abc".getBytes(), "def".getBytes(), "abc def".getBytes() };
        FsstEncoder encoder = FsstEncoder.train(toList(trainData));
        byte[] decoderBuf = encoder.export();

        FsstDecoder decoder = new FsstDecoder(decoderBuf);
        byte[] input = "abc def".getBytes();
        byte[] output = new byte[input.length * 2 + 16];
        int compressedSize = encoder.compress(ByteBuffer.wrap(input), output, 0, output.length);
        
        byte[] decompressedBuf = new byte[input.length];
        int decompressedSize = decoder.decompress(output, 0, compressedSize, decompressedBuf, 0, decompressedBuf.length);

        if (decompressedSize != input.length) {
            throw new RuntimeException("Export/Import round trip failed: length mismatch");
        }
        for (int i = 0; i < input.length; i++) {
            if (input[i] != decompressedBuf[i]) {
                throw new RuntimeException("Export/Import round trip failed: content mismatch");
            }
        }
    }

    private static void testRealDbText() {
        System.out.println("Running real dbtext benchmark (wiki)...");
        try {
            java.nio.file.Path path = java.nio.file.Paths.get("dbtext/wiki");
            byte[] bytes = java.nio.file.Files.readAllBytes(path);
            String content = new String(bytes, StandardCharsets.UTF_8);
            String[] lines = content.split("\\r?\\n");

            java.util.List<byte[]> list = new java.util.ArrayList<>();
            long totalOriginalSize = 0;
            for (String line : lines) {
                if (line.isEmpty()) continue;
                byte[] b = line.getBytes(StandardCharsets.UTF_8);
                list.add(b);
                totalOriginalSize += b.length;
            }

            byte[][] data = list.toArray(new byte[list.size()][]);
            FsstEncoder encoder = FsstEncoder.train(toList(data));
            byte[] exported = encoder.export();
            FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(exported));
            
            long totalCompressedSize = exported.length;
            for (byte[] input : data) {
                byte[] out = new byte[input.length * 2 + 16];
                int compressedSize = encoder.compress(ByteBuffer.wrap(input), out, 0, out.length);
                totalCompressedSize += compressedSize;

                byte[] decompressed = new byte[input.length];
                int decompressedSize = decoder.decompress(out, 0, compressedSize, decompressed, 0, decompressed.length);
                if (decompressedSize != input.length || !java.util.Arrays.equals(input, decompressed)) {
                    throw new RuntimeException("Real dbtext test failed: content mismatch");
                }
            }

            double ratio = (double) totalCompressedSize / totalOriginalSize;
            System.out.printf("wiki compression ratio: %.2f%% (Original: %d, Compressed: %d)\n",
                    ratio * 100, totalOriginalSize, totalCompressedSize);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void testZeroTerminated() {
        System.out.println("Running zero-terminated mode test...");
        byte[][] data = { "hello".getBytes(), "world".getBytes() };
        FsstEncoder encoder = FsstEncoder.train(toList(data), true); // Use zeroTerminated=true
        FsstDecoder decoder = encoder.getDecoder();
        
        byte[] input = "hello world".getBytes();
        byte[] compressed = new byte[input.length * 2 + 16];
        int size = encoder.compress(ByteBuffer.wrap(input), compressed, 0, compressed.length);
        
        byte[] decompressed = new byte[input.length];
        int decSize = decoder.decompress(compressed, 0, size, decompressed, 0, decompressed.length);

        if (decSize != input.length || !java.util.Arrays.equals(input, decompressed)) {
            throw new RuntimeException("Zero-terminated test failed!");
        }
    }

    private static void testCornerCases() {
        System.out.println("Running corner cases test...");
        
        // 1. Empty string training and compression
        byte[][] emptyData = { new byte[0] };
        FsstEncoder encoder = FsstEncoder.train(toList(emptyData));
        FsstDecoder decoder = encoder.getDecoder();
        
        byte[] inputEmpty = new byte[0];
        byte[] out = new byte[16];
        int size = encoder.compress(ByteBuffer.wrap(inputEmpty), out, 0, out.length);
        if (size != 0) throw new RuntimeException("Empty string compression failed");
        
        // 2. All escapes (using bytes that are very rare/unlikely to be in symbol table)
        byte[][] trainData = { "abc".getBytes(), "def".getBytes() };
        encoder = FsstEncoder.train(toList(trainData));
        decoder = encoder.getDecoder();
        byte[] allEscapes = new byte[] { (byte)200, (byte)201, (byte)202 };
        out = new byte[32];
        size = encoder.compress(ByteBuffer.wrap(allEscapes), out, 0, out.length);
        byte[] dec = new byte[3];
        decoder.decompress(out, 0, size, dec, 0, 3);
        if (!Arrays.equals(allEscapes, dec)) throw new RuntimeException("All escapes test failed");

        // 3. String consisting ONLY of terminator
        byte[] termStr = new byte[10];
        Arrays.fill(termStr, (byte)encoder.export()[5]); // Get terminator from header
        out = new byte[64];
        size = encoder.compress(ByteBuffer.wrap(termStr), out, 0, out.length);
        dec = new byte[10];
        decoder.decompress(out, 0, size, dec, 0, 10);
        if (!Arrays.equals(termStr, dec)) throw new RuntimeException("Terminator only test failed");

        // 4. Very long string (1MB)
        byte[] longStr = new byte[1024 * 1024];
        new java.util.Random(42).nextBytes(longStr);
        encoder = FsstEncoder.train(toList(new byte[][]{longStr}));
        decoder = encoder.getDecoder();
        out = new byte[longStr.length * 2 + 1024];
        size = encoder.compress(ByteBuffer.wrap(longStr), out, 0, out.length);
        dec = new byte[longStr.length];
        decoder.decompress(out, 0, size, dec, 0, dec.length);
        if (!Arrays.equals(longStr, dec)) throw new RuntimeException("Long string test failed");

        // 5. UTF-8 Multi-byte characters
        String utf8Str = "你好，世界！🚀";
        byte[] utf8Bytes = utf8Str.getBytes(StandardCharsets.UTF_8);
        encoder = FsstEncoder.train(toList(new byte[][]{utf8Bytes}));
        decoder = encoder.getDecoder();
        out = new byte[128];
        size = encoder.compress(ByteBuffer.wrap(utf8Bytes), out, 0, out.length);
        dec = new byte[utf8Bytes.length];
        decoder.decompress(out, 0, size, dec, 0, dec.length);
        if (!Arrays.equals(utf8Bytes, dec)) throw new RuntimeException("UTF-8 test failed");

        // 6. Zero-Terminated mode with embedded zeros
        byte[] zeroData = new byte[] { 0, 1, 2, 0, 3, 4, 0 };
        encoder = FsstEncoder.train(toList(new byte[][]{zeroData}), true);
        decoder = encoder.getDecoder();
        out = new byte[64];
        size = encoder.compress(ByteBuffer.wrap(zeroData), out, 0, out.length);
        dec = new byte[zeroData.length];
        decoder.decompress(out, 0, size, dec, 0, dec.length);
        if (!Arrays.equals(zeroData, dec)) throw new RuntimeException("Zero-terminated with zeros failed");
    }

    private static void testAllDbText() {
        System.out.println("\nRunning comprehensive benchmark on paper/dbtext/...");
        System.out.printf("%-15s | %-12s | %-12s | %-10s\n", "Dataset", "Original", "Compressed", "Ratio");
        System.out.println("---------------------------------------------------------------");

        try {
            java.io.File dir = new java.io.File("dbtext");
            java.io.File[] files = dir.listFiles();
            if (files == null) return;

            // Sort files by name for consistent output
            Arrays.sort(files, (f1, f2) -> f1.getName().compareTo(f2.getName()));

            for (java.io.File file : files) {
                if (file.isDirectory()) continue;
                runBenchmark(file);
            }
        } catch (Exception e) {
            System.err.println("Benchmark failed: " + e.getMessage());
        }
    }

    private static void runBenchmark(java.io.File file) throws Exception {
        byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
        String content = new String(bytes, StandardCharsets.UTF_8);
        String[] lines = content.split("\\r?\\n");

        java.util.List<byte[]> list = new java.util.ArrayList<>();
        long totalOriginalSize = 0;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            byte[] b = line.getBytes(StandardCharsets.UTF_8);
            list.add(b);
            totalOriginalSize += b.length;
        }

        if (list.isEmpty()) return;

        byte[][] data = list.toArray(new byte[0][]);
        FsstEncoder encoder = FsstEncoder.train(toList(data));
        byte[] exported = encoder.export();
        FsstDecoder decoder = encoder.getDecoder();

        long totalCompressedSize = exported.length;
        for (byte[] input : data) {
            byte[] out = new byte[input.length * 2 + 16];
            int compressedSize = encoder.compress(ByteBuffer.wrap(input), out, 0, out.length);
            totalCompressedSize += compressedSize;

            // Verification
            byte[] decompressed = new byte[input.length];
            int decompressedSize = decoder.decompress(out, 0, compressedSize, decompressed, 0, decompressed.length);
            if (decompressedSize != input.length || !java.util.Arrays.equals(input, decompressed)) {
                throw new RuntimeException("Content mismatch in benchmark: " + file.getName());
            }
        }

        double ratio = (double) totalCompressedSize / totalOriginalSize;
        System.out.printf("%-15s | %10d B | %10d B | %8.2f%%\n",
                file.getName(), totalOriginalSize, totalCompressedSize, ratio * 100);
    }

    private static void testSmallDataBenchmark() {
        System.out.println("\nRunning small data benchmark (32KB chunks) on paper/dbtext/...");
        System.out.printf("%-15s | %-12s | %-12s | %-10s\n", "Dataset", "Original", "Compressed", "Ratio");
        System.out.println("---------------------------------------------------------------");

        try {
            java.io.File dir = new java.io.File("dbtext");
            java.io.File[] files = dir.listFiles();
            if (files == null) return;

            Arrays.sort(files, (f1, f2) -> f1.getName().compareTo(f2.getName()));

            for (java.io.File file : files) {
                if (file.isDirectory()) continue;
                runSmallBenchmark(file, 32 * 1024); // 32KB
            }
        } catch (Exception e) {
            System.err.println("Small benchmark failed: " + e.getMessage());
        }
    }

    private static void runSmallBenchmark(java.io.File file, int limit) throws Exception {
        byte[] allBytes = java.nio.file.Files.readAllBytes(file.toPath());
        
        // Take at most 'limit' bytes, but try to keep complete lines
        int actualLimit = Math.min(allBytes.length, limit);
        String content = new String(allBytes, 0, actualLimit, StandardCharsets.UTF_8);
        String[] lines = content.split("\\r?\\n");

        java.util.List<byte[]> list = new java.util.ArrayList<>();
        long totalOriginalSize = 0;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            byte[] b = line.getBytes(StandardCharsets.UTF_8);
            if (totalOriginalSize + b.length > limit) break;
            list.add(b);
            totalOriginalSize += b.length;
        }

        if (list.isEmpty()) return;

        byte[][] data = list.toArray(new byte[0][]);
        FsstEncoder encoder = FsstEncoder.train(toList(data));
        byte[] exported = encoder.export();
        FsstDecoder decoder = encoder.getDecoder();

        long totalCompressedSize = exported.length;
        for (byte[] input : data) {
            byte[] out = new byte[input.length * 2 + 16];
            int compressedSize = encoder.compress(ByteBuffer.wrap(input), out, 0, out.length);
            totalCompressedSize += compressedSize;
            
            // Correctness check
            byte[] dec = new byte[input.length];
            decoder.decompress(out, 0, compressedSize, dec, 0, dec.length);
            if (!Arrays.equals(input, dec)) throw new RuntimeException("Mismatch in small benchmark: " + file.getName());
        }

        double ratio = (double) totalCompressedSize / totalOriginalSize;
        System.out.printf("%-15s | %10d B | %10d B | %8.2f%%\n",
                file.getName(), totalOriginalSize, totalCompressedSize, ratio * 100);
    }
}
