---
id: opensearch4s
title: "opensearch4s"
---

[opensearch4s](https://oss.sendline.now/opensearch4s/) is an OpenSearch client for Scala 3. It has a ZIO module, `opensearch4s-zio`.

## Introduction

One object defines an index: its mapping, its typed fields and the stored names of the codec. Queries, sorting and aggregations are built from those fields, so a query that does not suit the type of a field does not compile. On ZIO, effects are `Task` and streams are `ZStream`.

Key features of opensearch4s:
- **One Index Definition** — The mapping that creates the index and the fields used in queries come from the same object.
- **Typed Queries** — A `text` field has no `===`, and a nested field is reached only through `exists`.
- **Typed Aggregations** — A named tuple of aggregations returns a named tuple of results.
- **Typed Errors** — We match on `OpenSearchError.VersionConflict`, not on a status and a string.

## Installation

In order to use this library, we need to add the following line to our `build.sbt` file:

```scala
libraryDependencies += "now.sendline" %% "opensearch4s-zio" % "0.1.2"
```

## Example

In the following example, we create an index, save a book and search for it:

```scala
import zio.{Console, ZIO, ZIOAppDefault}

import opensearch4s.json.JsonCodec
import opensearch4s.{ClientSettings, Index, Refresh}
import opensearch4s.runtime.zio.OpenSearchClientResource

final case class Book(id: String, title: String, author: String, year: Int) derives JsonCodec

object Books extends Index[Book, String]("books", _.id):
  val title  = field.text(_.title, _.analyzer("english"))
  val author = field.keyword(_.author)
  val year   = field.number(_.year)

object Main extends ZIOAppDefault:
  def run =
    ZIO.scoped {
      for
        client <- OpenSearchClientResource(ClientSettings.of("http://localhost:9200"))
        books   = client.index(Books).withRefresh(Refresh.WaitFor)
        _      <- books.createIfAbsent
        _      <- books.save(Book("1", "Dune", "Frank Herbert", 1965))
        found  <- books.search(Books.title.matches("dune") && Books.year.lt(1970)).documents
        _      <- Console.printLine(found)
      yield ()
    }
```

For the full documentation, see the [opensearch4s documentation](https://oss.sendline.now/opensearch4s/).
