# FSST Java Implementation

High-performance Java implementation of [FSST (Fast Static Symbol Table)](https://www.vldb.org/pvldb/vol13/p2649-boncz.pdf), fully aligned with the C++ reference implementation.

**[中文版 README](README.md)**

## Overview

FSST is a compression algorithm optimized for short strings, delivering exceptional compression/decompression speeds (10+ GB/s) and solid compression ratios (typically 40-70%) in scenarios like database columnar storage and log compression. This implementation features:

- ✅ **Full C++ Alignment**: Includes all core features like Lossy Hash, Best Table Tracking, Sample Work Reduction, and Zero-Terminated mode
- ✅ **ByteBuffer Interface**: Supports efficient memory-mapped operations and zero-copy scenarios
- ✅ **Industrial-Grade Testing**: Validated against 23 real-world datasets (wiki, urls, genome, etc.) and extensive edge cases
- ✅ **Standalone**: No dependency on the original C++ codebase

## Directory Structure

```
java-fsst/
├── src/
│   ├── main/java/org/fsst/
│   │   ├── FsstEncoder.java    # Encoder (training + compression)
│   │   ├── FsstDecoder.java    # Decoder
│   │   └── Fsst.java            # High-level wrapper (optional)
│   └── test/java/org/fsst/
│       └── FsstTest.java        # Comprehensive test suite
├── dbtext/                      # Test datasets (23 real-world text files)
└── README.md
```

## Quick Start

### Compilation

From the `java-fsst` directory:

```bash
javac -d out src/main/java/org/fsst/*.java src/test/java/org/fsst/*.java
```

### Run Tests

```bash
java -cp out org.fsst.FsstTest
```

The test suite outputs:
- Basic functionality verification (encode/decode consistency)
- Random string compression ratios
- Compression benchmarks on 23 real datasets (full data + 32KB chunks)
- Corner cases (empty strings, UTF-8, 1MB large data, etc.)

Expected output example:
```
Running basic round trip test...
Compression ratio (including header): 2.67
...
Running comprehensive benchmark on paper/dbtext/...
Dataset         | Original     | Compressed   | Ratio     
---------------------------------------------------------------
wiki            |    2242244 B |    1468043 B |    65.47%
urls            |    6227875 B |    3027644 B |    48.61%
genome          |     900000 B |     301120 B |    33.46%
...
All tests passed!
```

## API Usage Guide

### Method 1: Using FsstEncoder/FsstDecoder (Recommended)

```java
import org.fsst.*;
import java.nio.ByteBuffer;
import java.util.*;

// 1. Training phase
List<ByteBuffer> trainingData = Arrays.asList(
    ByteBuffer.wrap("hello world".getBytes()),
    ByteBuffer.wrap("hello fsst".getBytes()),
    ByteBuffer.wrap("compression is fast".getBytes())
);
FsstEncoder encoder = FsstEncoder.train(trainingData, false);

// 2. Export symbol table (can be stored/transmitted)
byte[] symbolTable = encoder.export();

// 3. Compression
ByteBuffer input = ByteBuffer.wrap("hello world".getBytes());
byte[] compressed = new byte[input.remaining() * 2 + 16];
int compressedSize = encoder.compress(input, compressed, 0, compressed.length);

// 4. Decompression (using exported symbol table)
FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(symbolTable));
byte[] decompressed = new byte[11]; // Known original length
int decompressedSize = decoder.decompress(compressed, 0, compressedSize, 
                                          decompressed, 0, decompressed.length);
System.out.println(new String(decompressed, 0, decompressedSize)); // "hello world"
```

### Method 2: Using Fsst Wrapper Class (Simplified)

```java
import org.fsst.*;

// Training
byte[][] data = { "hello".getBytes(), "world".getBytes() };
Fsst fsst = Fsst.train(data);

// Compression
byte[] compressed = fsst.compress("hello world".getBytes());

// Decompression
byte[] decompressed = fsst.decompress(compressed, 11);
```

### Streaming Compression to OutputStream

```java
java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
encoder.compress(ByteBuffer.wrap(input), out);
byte[] compressed = out.toByteArray();
```

## Core Features

### 1. Lossy Hash
Employs a single-slot hash strategy where collisions directly discard longer symbols, achieving O(1) encoding speed.

### 2. Best Table Tracking
Across 5 training iterations, retains the best symbol table based on actual `Gain` metrics (`Weight × Count`).

### 3. Sample Work Reduction
Accelerates convergence by scanning only partial samples in early training rounds via the `sampleFrac` parameter.

### 4. Zero-Terminated Mode
Forces `terminator=0` to generate compressed streams compatible with C strings:

```java
FsstEncoder encoder = FsstEncoder.train(data, true); // zeroTerminated=true
```

### 5. Compact Serialization Format
Symbol tables use a 17-byte header + variable-length symbol data:

```
[4B version][1B suffixLim][1B terminator][1B reserved][1B endian][1B zeroTerminated][8B lenHisto]
```

## Performance Metrics

Test results on the `dbtext` datasets (including symbol table overhead):

| Dataset     | Original  | Compressed | Ratio   |
|-------------|-----------|------------|---------|
| genome      | 900 KB    | 301 KB     | 33.46%  |
| c_name      | 1800 KB   | 597 KB     | 33.18%  |
| urls        | 6227 KB   | 3027 KB    | 48.61%  |
| wiki        | 2242 KB   | 1468 KB    | 65.47%  |
| yago        | 1826 KB   | 1209 KB    | 66.22%  |

> **Note**: Compression ratios include the symbol table itself (~600-900 bytes). For small data chunks (< 32KB), this overhead becomes significant.

## Differences from C++ Version

1. **No AVX-512 Optimizations**: Java implementation removes hardware-accelerated instructions but maintains identical algorithmic logic.
2. **ByteBuffer First**: Uses `java.nio.ByteBuffer` instead of raw byte arrays, better suited for modern Java application scenarios.
3. **Memory Management**: Relies on JVM GC, no manual memory deallocation.

## Test Coverage

- ✅ Basic encode/decode consistency
- ✅ Random strings (500 × 100B)
- ✅ 23 real-world datasets (full + 32KB variants)
- ✅ Corner cases: empty strings, all-escapes, terminator-only, 1MB large data, UTF-8 multibyte, emoji
- ✅ Zero-Terminated mode (with embedded null bytes)

## License

This implementation follows the open-source license of the original FSST project.

## References

- [FSST: Fast Random Access String Compression (VLDB 2020)](https://www.vldb.org/pvldb/vol13/p2649-boncz.pdf)
- [Original C++ Implementation](https://github.com/cwida/fsst)
