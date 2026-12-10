# Introduction to ZIO Streams Compress

> [ZIO Streams Compress](https://github.com/zio/zio-streams-compress) integrates several compression algorithms and archive formats with [ZIO Streams](https://zio.dev). Every codec and archive format is a pipeline, so it fits into a stream with `ZStream#via` like any other operator.

[![Production Ready](https://img.shields.io/badge/Project%20Stage-Production%20Ready-brightgreen.svg)](https://github.com/zio/zio/wiki/Project-Stages) ![CI Badge](https://github.com/zio/zio-streams-compress/workflows/CI/badge.svg) [![Sonatype Releases](https://img.shields.io/maven-central/v/dev.zio/zio-streams-compress-core_2.13.svg?label=Sonatype%20Release)](https://central.sonatype.com/artifact/dev.zio/zio-streams-compress-core_2.13) [![Sonatype Snapshots](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fcentral.sonatype.com%2Frepository%2Fmaven-snapshots%2Fdev%2Fzio%2Fzio-streams-compress-core_2.13%2Fmaven-metadata.xml&label=Sonatype%20Snapshot)](https://central.sonatype.com/repository/maven-snapshots/dev/zio/zio-streams-compress-core_2.13/) [![javadoc](https://javadoc.io/badge2/dev.zio/zio-streams-compress-core_2.13/javadoc.svg)](https://javadoc.io/doc/dev.zio/zio-streams-compress-core_2.13) [![ZIO Streams Compress](https://img.shields.io/github/stars/zio/zio-streams-compress?style=social)](https://github.com/zio/zio-streams-compress) [![Scala Steward badge](https://img.shields.io/badge/Scala_Steward-helping-blue.svg?style=flat&logo=data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAA4AAAAQCAMAAAARSr4IAAAAVFBMVEUAAACHjojlOy5NWlrKzcYRKjGFjIbp293YycuLa3pYY2LSqql4f3pCUFTgSjNodYRmcXUsPD/NTTbjRS+2jomhgnzNc223cGvZS0HaSD0XLjbaSjElhIr+AAAAAXRSTlMAQObYZgAAAHlJREFUCNdNyosOwyAIhWHAQS1Vt7a77/3fcxxdmv0xwmckutAR1nkm4ggbyEcg/wWmlGLDAA3oL50xi6fk5ffZ3E2E3QfZDCcCN2YtbEWZt+Drc6u6rlqv7Uk0LdKqqr5rk2UCRXOk0vmQKGfc94nOJyQjouF9H/wCc9gECEYfONoAAAAASUVORK5CYII=)](https://scala-steward.org)

## Installation

The library is published for Scala 3, 2.13 and 2.12, and runs on the JVM only. Scala.js and Scala Native are not supported; PRs for them are welcome. As of 2.1.3, it requires ZIO 2.1.25 or later.

The `core` module holds the shared interfaces. Every codec and archive module in [Modules](#modules) depends on it and pulls it in, so you rarely add it on its own:

```sbt
// zio-streams-compress-core: Compressor, Decompressor, Archiver, Unarchiver and ArchiveEntry interfaces
libraryDependencies += "dev.zio" %% "zio-streams-compress-core" % "3.0.2"
```

## Modules

Each format lives in its own module, so a project only pulls in the third-party libraries of the formats it uses. Add the modules you need.

### Compression Codecs

A codec compresses or decompresses one stream of bytes:

```sbt
// zio-streams-compress-gzip: Gzip compressor and decompressor, built on the JDK
libraryDependencies += "dev.zio" %% "zio-streams-compress-gzip" % "3.0.2"

// zio-streams-compress-zstd: Zstandard compressor and decompressor, built on zstd-jni (native)
libraryDependencies += "dev.zio" %% "zio-streams-compress-zstd" % "3.0.2"

// zio-streams-compress-brotli: Brotli decompressor only, built on the pure-Java Brotli decoder
libraryDependencies += "dev.zio" %% "zio-streams-compress-brotli" % "3.0.2"

// zio-streams-compress-brotli4j: Brotli compressor and decompressor, built on Brotli4J (native)
libraryDependencies += "dev.zio" %% "zio-streams-compress-brotli4j" % "3.0.2"

// zio-streams-compress-bzip2: Bzip2 compressor and decompressor, built on Apache Commons Compress
libraryDependencies += "dev.zio" %% "zio-streams-compress-bzip2" % "3.0.2"

// zio-streams-compress-lz4: LZ4 frame compressor and decompressor, built on lz4-java
libraryDependencies += "dev.zio" %% "zio-streams-compress-lz4" % "3.0.2"

// zio-streams-compress-snappy: Snappy compressor and decompressor (framed and basic formats; Hadoop format write-only), built on snappy-java
libraryDependencies += "dev.zio" %% "zio-streams-compress-snappy" % "3.0.2"
```

Each codec has a reference page: [Gzip](./reference-gzip.md), [Zstd](./reference-zstd.md), [Brotli](./reference-brotli.md), [Brotli4J](./reference-brotli4j.md), [Bzip2](./reference-bzip2.md), [LZ4](./reference-lz4.md) and [Snappy](./reference-snappy.md). [Choosing a Codec or Archive Format](./choosing-a-codec.md) compares them.

### Archive Formats

An archive format bundles many named entries into one stream of bytes:

```sbt
// zio-streams-compress-zip: ZIP archiver and unarchiver, built on the JDK; entry sizes may be unknown
libraryDependencies += "dev.zio" %% "zio-streams-compress-zip" % "3.0.2"

// zio-streams-compress-zip4j: ZIP archiver and unarchiver with password protection (ZIP standard and AES), built on Zip4J
libraryDependencies += "dev.zio" %% "zio-streams-compress-zip4j" % "3.0.2"

// zio-streams-compress-tar: Tar archiver and unarchiver, built on Apache Commons Compress
libraryDependencies += "dev.zio" %% "zio-streams-compress-tar" % "3.0.2"
```

Each archive format has a reference page: [Zip](./reference-zip.md), [Zip4J](./reference-zip4j.md) and [Tar](./reference-tar.md).

## Example

The example below compresses a file with Gzip, lists the entries of a Tar archive compressed with Gzip, and creates a ZIP archive:

```scala
import zio._
import zio.compress._
import zio.stream._

object ExampleApp extends ZIOAppDefault {
  override def run: ZIO[Any, Any, Any] =
    for {
      // Compress a file with Gzip
      _ <- ZStream
             .fromFileName("file")
             .via(GzipCompressor.compress)
             .run(ZSink.fromFileName("file.gz"))

      // List all items in a gzipped tar archive
      _ <- ZStream
             .fromFileName("file.tgz")
             .via(GzipDecompressor.decompress)
             .via(TarUnarchiver().list)
             .mapZIO { entry =>
               Console.printLine(s"${entry.name} ${entry.uncompressedSize.getOrElse(-1L)}")
             }
             .runDrain

      // Create a ZIP archive with one entry
      _ <- ZStream(entry("file1.txt", "Hello world!".getBytes("UTF-8")))
             .via(ZipArchiver().archive)
             .run(ZSink.fromFileName("file.zip"))
    } yield ()

  private def entry(
    name: String,
    content: Array[Byte],
  ): (ArchiveEntry[Option, Any], ZStream[Any, Throwable, Byte]) =
    (ArchiveEntry[Option, Any](name), ZStream.fromIterable(content))
}
```

When you read an archive with `Unarchiver#unarchive`, read each entry's content completely before the next entry is emitted, or the pipeline locks up. [How Unarchiving Streams Entries](./streaming-unarchiving.md) explains why.

## Where to Go Next

- [Getting Started](./getting-started.md) adds a module and runs a first program.
- [Choosing a Codec or Archive Format](./choosing-a-codec.md) compares the formats.
- [How Unarchiving Streams Entries](./streaming-unarchiving.md) explains the one rule for reading archives.
- The reference pages describe every option and default, from [Core Interfaces](./reference-core.md) to [Tar](./reference-tar.md).
- [Tutorial: Compress and Archive Files](./tutorial-compress-and-archive.md) walks through the basics in order.
- The How-to Guides solve one task each, for example [How to Write a Password-Protected ZIP](./how-to-write-encrypted-zip.md).

## AI statement

AI is used to complete and validate all documentation and scaladocs of the public APIs. The code is 100% architected and 99%+ written by humans; AI contributions are limited to a few lines at a time.
