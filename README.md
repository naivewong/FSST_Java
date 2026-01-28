# FSST Java Implementation

[FSST (Fast Static Symbol Table)](https://www.vldb.org/pvldb/vol13/p2649-boncz.pdf) 的高性能 Java 实现，完全对齐 C++ 原版算法逻辑。

**[English README](README_EN.md)**

## 项目简介

FSST 是一种专为短字符串优化的压缩算法，在数据库列存储、日志压缩等场景下具有极高的压缩/解压速度（10+ GB/s）和良好的压缩率（通常 40-70%）。本项目实现了：

- ✅ **完整对齐 C++ 原版**：包含 Lossy Hash、Best Table Tracking、Sample Work Reduction、Zero-Terminated 模式等核心特性
- ✅ **ByteBuffer 接口**：支持高效的内存映射和零拷贝操作
- ✅ **工业级测试**：覆盖 23 个真实数据集（wiki、urls、genome 等）和多种边界场景
- ✅ **独立运行**：无需依赖原 C++ 代码库

## 目录结构

```
java-fsst/
├── src/
│   ├── main/java/org/fsst/
│   │   ├── FsstEncoder.java    # 编码器（训练 + 压缩）
│   │   ├── FsstDecoder.java    # 解码器
│   │   └── Fsst.java            # 高层封装（可选使用）
│   └── test/java/org/fsst/
│       └── FsstTest.java        # 完整测试套件
├── dbtext/                      # 测试数据集（23 个真实文本文件）
└── README.md
```

## 快速开始

### 编译

在 `java-fsst` 目录下执行：

```bash
javac -d out src/main/java/org/fsst/*.java src/test/java/org/fsst/*.java
```

### 运行测试

```bash
java -cp out org.fsst.FsstTest
```

测试将输出：
- 基础功能验证（编解码一致性）
- 随机字符串压缩率
- 23 个真实数据集的压缩基准（完整数据 + 32KB 小数据块）
- Corner Cases（空字符串、UTF-8、1MB 大数据等）

预期结果示例：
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

## API 使用指南

### 方式一：使用 FsstEncoder/FsstDecoder（推荐）

```java
import org.fsst.*;
import java.nio.ByteBuffer;
import java.util.*;

// 1. 训练阶段
List<ByteBuffer> trainingData = Arrays.asList(
    ByteBuffer.wrap("hello world".getBytes()),
    ByteBuffer.wrap("hello fsst".getBytes()),
    ByteBuffer.wrap("compression is fast".getBytes())
);
FsstEncoder encoder = FsstEncoder.train(trainingData, false);

// 2. 导出符号表（可存储/传输）
byte[] symbolTable = encoder.export();

// 3. 压缩
ByteBuffer input = ByteBuffer.wrap("hello world".getBytes());
byte[] compressed = new byte[input.remaining() * 2 + 16];
int compressedSize = encoder.compress(input, compressed, 0, compressed.length);

// 4. 解压（使用导出的符号表）
FsstDecoder decoder = new FsstDecoder(ByteBuffer.wrap(symbolTable));
byte[] decompressed = new byte[11]; // 已知原始长度
int decompressedSize = decoder.decompress(compressed, 0, compressedSize, 
                                          decompressed, 0, decompressed.length);
System.out.println(new String(decompressed, 0, decompressedSize)); // "hello world"
```

### 方式二：使用 Fsst 封装类（简化版）

```java
import org.fsst.*;

// 训练
byte[][] data = { "hello".getBytes(), "world".getBytes() };
Fsst fsst = Fsst.train(data);

// 压缩
byte[] compressed = fsst.compress("hello world".getBytes());

// 解压
byte[] decompressed = fsst.decompress(compressed, 11);
```

### 流式压缩到 OutputStream

```java
java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
encoder.compress(ByteBuffer.wrap(input), out);
byte[] compressed = out.toByteArray();
```

## 核心特性

### 1. Lossy Hash
采用单槽哈希策略，冲突时直接舍弃长符号，换取 O(1) 编码速度。

### 2. Best Table Tracking
在 5 轮迭代中，基于实际 `Gain` 指标（`Weight × Count`）保留最优符号表。

### 3. Sample Work Reduction
训练早期通过 `sampleFrac` 参数仅扫描部分样本，加速收敛。

### 4. Zero-Terminated 模式
强制 `terminator=0`，生成与 C 字符串兼容的压缩流：

```java
FsstEncoder encoder = FsstEncoder.train(data, true); // zeroTerminated=true
```

### 5. 紧凑序列化格式
符号表采用 17 字节 Header + 变长符号数据：

```
[4B version][1B suffixLim][1B terminator][1B reserved][1B endian][1B zeroTerminated][8B lenHisto]
```

## 性能指标

基于 `dbtext` 数据集的测试结果（包含符号表开销）：

| 数据集      | 原始大小   | 压缩后    | 压缩率   |
|-------------|-----------|----------|----------|
| genome      | 900 KB    | 301 KB   | 33.46%   |
| c_name      | 1800 KB   | 597 KB   | 33.18%   |
| urls        | 6227 KB   | 3027 KB  | 48.61%   |
| wiki        | 2242 KB   | 1468 KB  | 65.47%   |
| yago        | 1826 KB   | 1209 KB  | 66.22%   |

> **注意**：压缩率包含了符号表本身的大小（通常 ~600-900 字节）。对于小数据块（< 32KB），符号表开销占比显著。

## 与 C++ 版本的差异

1. **无 AVX-512 优化**：Java 实现移除了硬件加速指令，但算法逻辑完全一致。
2. **ByteBuffer 优先**：使用 `java.nio.ByteBuffer` 替代裸字节数组，更适配现代 Java 应用场景。
3. **内存管理**：依赖 JVM GC，无手动内存释放。

## 测试覆盖

- ✅ 基础编解码一致性
- ✅ 随机字符串（500 × 100B）
- ✅ 23 个真实数据集（完整 + 32KB 规格）
- ✅ Corner Cases：空字符串、全转义、纯终止符、1MB 大数据、UTF-8 多字节、Emoji
- ✅ Zero-Terminated 模式（嵌入空字节场景）

## 许可证

本实现遵循原始 FSST 项目的开源协议。

## 参考文献

- [FSST: Fast Random Access String Compression (VLDB 2020)](https://www.vldb.org/pvldb/vol13/p2649-boncz.pdf)
- [原始 C++ 实现](https://github.com/cwida/fsst)
