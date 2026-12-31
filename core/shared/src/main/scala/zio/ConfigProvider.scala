/*
 * Copyright 2022-2024 John A. De Goes and the ZIO Contributors
 *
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
 */
package zio

import scala.annotation.tailrec
import scala.collection.immutable.TreeSet
import scala.util.Try

/**
 * A ConfigProvider is a service that provides configuration given a description
 * of the structure of that configuration.
 *
 * `load` reads a [[Config]] description and fails with a `Config.Error` when
 * data is missing or invalid. `ZIO.config` loads with the provider of the
 * current fiber, which is `ConfigProvider.defaultProvider` (each value from the
 * environment variables, then from the system properties) unless
 * `Runtime.setConfigProvider` or `ZIO.withConfigProvider` replaces it.
 * `fromMap`, `fromEnv`, `fromProps` and `fromAppArgs` build providers that read
 * a map, the environment variables, the system properties and command-line
 * arguments. `orElse` combines two providers value by value, `nested` and
 * `unnested` move the data of a provider under or out of a name, and
 * `kebabCase`, `snakeCase`, `upperCase` and `contramapPath` rename the keys
 * that a provider looks up.
 *
 * {{{
 * val provider: ConfigProvider =
 *   ConfigProvider
 *     .fromMap(Map("db-host" -> "db.internal"))
 *     .kebabCase
 *     .orElse(ConfigProvider.fromMap(Map("dbHost" -> "localhost", "dbPort" -> "5432")))
 *
 * val database: IO[Config.Error, (String, Int)] = provider.load(Config.string("dbHost") ++ Config.int("dbPort"))
 * // succeeds with (db.internal,5432)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/configuration/ Configuration]]
 */
trait ConfigProvider {
  self =>

  /**
   * Loads the specified configuration, or fails with a config error.
   */
  def load[A](config: Config[A])(implicit trace: Trace): IO[Config.Error, A]

  /**
   * Loads the configuration of type `A` using implicit Config[A], or fails with
   * a config error.
   */
  def load[A](implicit trace: Trace, config: Config[A]): IO[Config.Error, A] = load(config)

  /**
   * Returns a new config provider that will automatically transform the names
   * of each path it looks up with the specified function. This can be utilized
   * to adapt the names of configuration properties from one naming convention
   * to another.
   *
   * The names of the keys that `Config.table` finds are used unchanged when the
   * values of the table are bare primitives, such as `Config.string`,
   * `Config.boolean`, `Config.bigInt` or `Config.secret`. When the values are
   * other configs, the keys are passed to `f` as well: for example
   * `Config.int`, `Config.long`, `Config.double`, `Config.logLevel` and
   * `Config.uri` (which convert a primitive with `map` or `mapOrFail`), a
   * `zip`, `Config.string("host")` or `Config.listOf(Config.string)`. With
   * `optional` values, a renamed key that is not found reads as `None`. On a
   * provider that does not override `flatten`, the result dies when it loads a
   * value (see `flatten`).
   */
  final def contramapPath(f: String => String): ConfigProvider =
    ConfigProvider.fromFlat(self.flatten.contramapPath(f))

  /**
   * Flattens this config provider into a simplified config provider that knows
   * only how to deal with flat (key/value) properties.
   *
   * A provider built with `ConfigProvider.fromFlat`, such as those of
   * `fromMap`, `fromEnv`, `fromProps`, `fromAppArgs` and `consoleProvider`,
   * returns its `Flat`. This default implementation returns a `Flat` whose
   * methods die with `NotImplementedError("ConfigProvider#flatten")`, so on a
   * provider that does not override `flatten`, the providers returned by
   * `contramapPath`, `nested`, `unnested`, `orElse`, `within` and the case
   * conversions die when they load a value, such as `Config.int("port")`.
   */
  def flatten: ConfigProvider.Flat =
    new ConfigProvider.Flat {
      def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit trace: Trace): IO[Config.Error, Chunk[A]] =
        ZIO.die(new NotImplementedError("ConfigProvider#flatten"))

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        ZIO.die(new NotImplementedError("ConfigProvider#flatten"))
    }

  /**
   * Returns a new config provider that will automatically convert all property
   * names to kebab case. This can be utilized to adapt the names of
   * configuration properties from the default naming convention of camel case
   * to the naming convention of a config provider.
   *
   * Note: This method now correctly handles numbers in camelCase names (e.g.,
   * "myValue123" becomes "my-value-123"). For backward compatibility with the
   * legacy behavior, use [[kebabCaseLegacy]].
   *
   * It renames through `contramapPath`, so the keys that `Config.table` finds
   * are renamed only as described there.
   */
  final def kebabCase: ConfigProvider =
    contramapPath { name =>
      // Handle the sequence of transformations to convert camelCase to kebab-case
      name
        // Insert dash between lowercase and uppercase letters
        .replaceAll("([a-z])([A-Z])", "$1-$2")
        // Insert dash between letters and numbers
        .replaceAll("([a-zA-Z])([0-9])", "$1-$2")
        // Insert dash between numbers and uppercase letters
        .replaceAll("([0-9])([A-Z])", "$1-$2")
        // Handle multiple consecutive uppercase letters
        .replaceAll("([A-Z]+)([A-Z][a-z])", "$1-$2")
        .toLowerCase
    }

  /**
   * Legacy implementation of kebab case conversion that maintains backward
   * compatibility with ZIO 2.0.x behavior. This method does not handle numbers
   * in camelCase names (e.g., "myValue123" becomes "my-value123").
   *
   * Consider migrating to [[kebabCase]] for better handling of numbers.
   *
   * @deprecated
   *   Use [[kebabCase]] for improved number handling
   */
  @deprecated("Use kebabCase for improved number handling", "2.1.20")
  final def kebabCaseLegacy: ConfigProvider =
    contramapPath(_.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase)

  /**
   * Returns a new config provider that will automatically convert all property
   * names to lower case. This can be utilized to adapt the names of
   * configuration properties from the default naming convention of camel case
   * to the naming convention of a config provider.
   *
   * It renames through `contramapPath`, so the keys that `Config.table` finds
   * are renamed only as described there.
   */
  final def lowerCase: ConfigProvider =
    contramapPath(_.toLowerCase)

  /**
   * Returns a new config provider that will automatically nest all
   * configuration under the specified property name. This can be utilized to
   * aggregate separate configuration sources that are all required to load a
   * single configuration value.
   */
  final def nested(name: String): ConfigProvider =
    ConfigProvider.fromFlat(self.flatten.nested(name))

  /**
   * Returns a new config provider that preferentially loads configuration data
   * from this one, but which will fall back to the specified alternate provider
   * if there are any issues loading the configuration from this provider.
   *
   * The fallback happens for each value that is looked up, so one config can
   * read some values from this provider and others from `that`. When both fail,
   * the error is the `Config.Error.Or` of the two errors. For `Config.table`
   * and indexed sequences, the property names come from this provider when it
   * has any under the path, and from `that` otherwise.
   */
  final def orElse(that: ConfigProvider): ConfigProvider =
    ConfigProvider.fromFlat(self.flatten.orElse(that.flatten))

  /**
   * Returns a new config provider that will automatically convert all property
   * names to snake case. This can be utilized to adapt the names of
   * configuration properties from the default naming convention of camel case
   * to the naming convention of a config provider.
   *
   * Note: This method now correctly handles numbers in camelCase names (e.g.,
   * "myValue123" becomes "my_value_123"). For backward compatibility with the
   * legacy behavior, use [[snakeCaseLegacy]].
   *
   * It renames through `contramapPath`, so the keys that `Config.table` finds
   * are renamed only as described there.
   */
  final def snakeCase: ConfigProvider =
    contramapPath { name =>
      // Handle the sequence of transformations to convert camelCase to snake_case
      name
        // Insert underscore between lowercase and uppercase letters
        .replaceAll("([a-z])([A-Z])", "$1_$2")
        // Insert underscore between letters and numbers
        .replaceAll("([a-zA-Z])([0-9])", "$1_$2")
        // Insert underscore between numbers and uppercase letters
        .replaceAll("([0-9])([A-Z])", "$1_$2")
        // Handle multiple consecutive uppercase letters
        .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
        .toLowerCase
    }

  /**
   * Legacy implementation of snake case conversion that maintains backward
   * compatibility with ZIO 2.0.x behavior. This method does not handle numbers
   * in camelCase names (e.g., "myValue123" becomes "my_value123").
   *
   * Consider migrating to [[snakeCase]] for improved number handling.
   *
   * @deprecated
   *   Use [[snakeCase]] for improved number handling
   */
  @deprecated("Use snakeCase for improved number handling", "2.1.0")
  final def snakeCaseLegacy: ConfigProvider =
    contramapPath(_.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase)

  /**
   * Returns a new config provider that will automatically unnest all
   * configuration from the specified property name.
   */
  final def unnested(name: String): ConfigProvider =
    ConfigProvider.fromFlat(self.flatten.unnested(name))

  /**
   * Returns a new config provider that will automatically convert all property
   * names to upper case. This can be utilized to adapt the names of
   * configuration properties from the default naming convention of camel case
   * to the naming convention of a config provider.
   *
   * It renames through `contramapPath`, so the keys that `Config.table` finds
   * are renamed only as described there.
   */
  final def upperCase: ConfigProvider =
    contramapPath(_.toUpperCase)

  /**
   * Returns a new config provider that transforms the config provider with the
   * specified function within the specified path.
   *
   * Values outside `path`, and values inside it that the transformed provider
   * fails to load, are read from this provider.
   */
  final def within(path: Chunk[String])(f: ConfigProvider => ConfigProvider): ConfigProvider = {
    val unnested = path.foldLeft(self)((configProvider, name) => configProvider.unnested(name))
    val nested   = path.foldRight(f(unnested))((name, configProvider) => configProvider.nested(name))
    nested.orElse(self)
  }
}

/**
 * Constructors of [[ConfigProvider]]: the providers that read environment
 * variables (`envProvider`, `fromEnv`), system properties (`propsProvider`,
 * `fromProps`), command-line arguments (`fromAppArgs`), the console
 * (`consoleProvider`) and maps (`fromMap`), the default provider, and
 * `fromFlat`, which builds a provider from flat key/value lookups.
 */
object ConfigProvider {

  /**
   * The tag that describes the ConfigProvider service.
   */
  implicit val tag: Tag[ConfigProvider] = Tag(EnvironmentTag.tagFromTagMacro[ConfigProvider])

  /**
   * A simplified config provider that knows only how to deal with flat
   * (key/value) properties. Because these providers are common, there is
   * special support for implementing them.
   */
  trait Flat {
    self =>

    import Flat._

    /**
     * Loads the values of the primitive `config` at `path`, which `patch` has
     * already changed. The providers of `fromMap`, `fromEnv` and `fromProps`
     * return several values when the value at `path` holds a delimited
     * sequence, and fail with `Config.Error.MissingData` when there is nothing
     * at `path`.
     */
    def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit trace: Trace): IO[Config.Error, Chunk[A]]

    /**
     * Returns the names of the properties directly under `path`. `Config.table`
     * uses them as keys, and sequences use them to find indexed keys such as
     * `ports[0]`.
     */
    def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]]

    /**
     * Returns a flat provider whose `patch` also applies `f` to each name of a
     * path.
     */
    def contramapPath(f: String => String): Flat =
      new Flat {
        override def load[A](path: Chunk[String], config: Config.Primitive[A], split: Boolean)(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          self.load(path, config, split)

        def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
          self.enumerateChildren(path)

        def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          load(path, config, true)

        override def patch: PathPatch =
          self.patch.mapName(f)
      }

    /**
     * Loads the values of `config` at `path`, where `split` says whether to
     * split a value at the sequence delimiter. `ConfigProvider.fromFlat` passes
     * `true` when it loads the elements of a sequence, and `false` for a value
     * that is not inside a sequence. This default implementation ignores
     * `split` and calls the two-argument `load`.
     */
    def load[A](path: Chunk[String], config: Config.Primitive[A], split: Boolean)(implicit
      trace: Trace
    ): IO[Config.Error, Chunk[A]] =
      load(path, config)

    /**
     * Returns a flat provider whose `patch` also puts `name` in front of each
     * path.
     */
    final def nested(name: String): Flat =
      new Flat {
        override def load[A](path: Chunk[String], config: Config.Primitive[A], split: Boolean)(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          self.load(path, config, split)

        def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
          self.enumerateChildren(path)

        def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          load(path, config, true)

        override def patch: PathPatch =
          self.patch.nested(name)
      }

    /**
     * The change that `ConfigProvider.fromFlat` applies to each path before it
     * calls `load` or `enumerateChildren`, built by `contramapPath`, `nested`
     * and `unnested`. It is `PathPatch.empty` by default.
     */
    def patch: PathPatch =
      PathPatch.empty

    /**
     * Returns a flat provider that loads each value from this provider and,
     * when that fails, from `that`, each with its own `patch`. When both fail,
     * the error is the `Config.Error.Or` of the two errors. `enumerateChildren`
     * returns the names of this provider when it has any, and those of `that`
     * otherwise.
     */
    final def orElse(that: Flat): Flat =
      new Flat {
        override def load[A](path: Chunk[String], config: Config.Primitive[A], split: Boolean)(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          ZIO
            .fromEither(self.patch(path))
            .flatMap(self.load(_, config, split))
            .catchAll(e1 =>
              ZIO
                .fromEither(that.patch(path))
                .flatMap(that.load(_, config, split))
                .catchAll(e2 => ZIO.fail(e1 || e2))
            )

        def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
          for {
            l <- ZIO.fromEither(self.patch(path)).flatMap(self.enumerateChildren).either
            r <- ZIO.fromEither(that.patch(path)).flatMap(that.enumerateChildren).either
            result <- (l, r) match {
                        case (Left(e1), Left(e2)) => ZIO.fail(e1 && e2)
                        case (Left(_), Right(r))  => ZIO.succeed(r)
                        case (Right(l), Left(_))  => ZIO.succeed(l)
                        case (Right(l), Right(r)) => ZIO.succeed(if (l.nonEmpty) l else r)
                      }
          } yield result

        def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          load(path, config, true)

        override def patch: PathPatch =
          PathPatch.empty
      }

    /**
     * Returns a flat provider whose `patch` also removes `name` from the front
     * of each path, and fails with `Config.Error.MissingData` for a path that
     * does not start with `name`.
     */
    final def unnested(name: String): Flat =
      new Flat {
        override def load[A](path: Chunk[String], config: Config.Primitive[A], split: Boolean)(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          self.load(path, config, split)

        def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
          self.enumerateChildren(path)

        def load[A](path: Chunk[String], config: Config.Primitive[A])(implicit
          trace: Trace
        ): IO[Config.Error, Chunk[A]] =
          load(path, config, true)

        override def patch: PathPatch =
          self.patch.unnested(name)
      }
  }

  /** The `PathPatch` type and helpers for writing `Flat` providers. */
  object Flat {

    /**
     * A change to a configuration path, made of renames (`mapName`), added
     * prefixes (`nested`) and removed prefixes (`unnested`), which apply in the
     * order they were added.
     *
     * {{{
     * import zio.ConfigProvider.Flat.PathPatch
     *
     * val patch: PathPatch = PathPatch.empty.nested("app").mapName(_.toUpperCase)
     *
     * val patched: Either[Config.Error, Chunk[String]] = patch(Chunk("port"))
     * // Right(Chunk(APP,PORT))
     * }}}
     */
    sealed trait PathPatch {
      self =>

      import PathPatch._

      /**
       * Applies this patch to `path`. It fails with `Config.Error.MissingData`
       * when an `unnested` step finds a path that does not start with its name.
       */
      def apply[A](path: Chunk[String]): Either[Config.Error, Chunk[String]] = {

        @tailrec
        def loop(path: Chunk[String], patches: List[PathPatch]): Either[Config.Error, Chunk[String]] =
          patches match {
            case AndThen(first, second) :: tail =>
              loop(path, first :: second :: tail)
            case Empty :: tail =>
              loop(path, tail)
            case MapName(f) :: tail =>
              loop(path.map(f), tail)
            case Nested(name) :: tail =>
              loop(name +: path, tail)
            case Unnested(name) :: tail =>
              if (path.headOption.contains(name)) loop(path.tail, tail)
              else Left(Config.Error.MissingData(path, s"Expected $name to be in path in ConfigProvider#unnested"))
            case Nil =>
              Right(path)
          }

        loop(path, List(self))
      }

      /**
       * Returns this patch followed by applying `f` to each name of the path.
       */
      def mapName(f: String => String): PathPatch =
        AndThen(self, MapName(f))

      /** Returns this patch followed by putting `name` in front of the path. */
      def nested(name: String): PathPatch =
        AndThen(self, Nested(name))

      /**
       * Returns this patch followed by removing `name` from the front of the
       * path.
       */
      def unnested(name: String): PathPatch =
        AndThen(self, Unnested(name))
    }

    /** The empty `PathPatch`, from which the other patches are built. */
    object PathPatch {

      /** The patch that leaves a path unchanged. */
      val empty: PathPatch =
        Empty

      private final case class AndThen(first: PathPatch, second: PathPatch) extends PathPatch
      private case object Empty                                             extends PathPatch
      private final case class MapName(f: String => String)                 extends PathPatch
      private final case class Nested(name: String)                         extends PathPatch
      private final case class Unnested(name: String)                       extends PathPatch
    }

    /** Helpers for writing `Flat` providers. */
    object util {

      /**
       * Splits `text` at the regular expression `escapedDelim` and removes the
       * whitespace around each delimiter; empty parts at the end are dropped.
       * Quote a literal delimiter with `java.util.regex.Pattern.quote`.
       * Splitting `a , b,c,` at a quoted `,` gives `Chunk(a,b,c)`.
       */
      def splitPathString(text: String, escapedDelim: String): Chunk[String] =
        Chunk.fromArray(text.split("\\s*" + escapedDelim + "\\s*"))

      /**
       * Parses `text` with `primitive`. When `split` is `true`, it first splits
       * `text` with `splitPathString` and parses each trimmed part. Errors get
       * `path` in front of their path; `name` is not used.
       */
      def parsePrimitive[A](
        text: String,
        path: Chunk[String],
        name: String,
        primitive: Config.Primitive[A],
        escapedDelim: String,
        split: Boolean
      ): IO[Config.Error, Chunk[A]] = {
        val name = path.lastOption.getOrElse("<unnamed>")

        if (!split)
          ZIO
            .fromEither(primitive.parse(text))
            .map(Chunk(_))
            .mapError(_.prefixed(path))
        else {

          ZIO
            .foreach(splitPathString(text, escapedDelim))(s => ZIO.fromEither(primitive.parse(s.trim)))
            .mapError(_.prefixed(path))
        }
      }

      /**
       * The same as the six-argument `parsePrimitive` with `split` set to
       * `true`.
       */
      def parsePrimitive[A](
        text: String,
        path: Chunk[String],
        name: String,
        primitive: Config.Primitive[A],
        escapedDelim: String
      ): IO[Config.Error, Chunk[A]] =
        parsePrimitive(text, path, name, primitive, escapedDelim, true)
    }
  }

  /**
   * A config provider layer that loads configuration from interactive console
   * prompts, using the `Console` service of the current fiber.
   */
  lazy val console: ZLayer[Any, Nothing, ConfigProvider] =
    ZLayer.succeed(consoleProvider)

  /** The same as `consoleProvider()`. */
  lazy val consoleProvider: ConfigProvider =
    consoleProvider()

  /**
   * A config provider that asks for each value on the console with the current
   * `Console` service. For `Config.int("port")` it prints `Please enter an
   * integer property for property port:` and reads one line. For a table or a
   * sequence, it first prints `Enter the keys you want for the table`, followed
   * by the path, and reads a comma-separated line of keys. Values of sequences
   * are split at `seqDelim`. When the console can't be read, loading fails with
   * `Config.Error.SourceUnavailable`.
   */
  def consoleProvider(seqDelim: String = ","): ConfigProvider =
    fromFlat(new Flat {
      val escapedSeqDelim = java.util.regex.Pattern.quote(seqDelim)

      override def load[A](path: Chunk[String], primitive: Config.Primitive[A], split: Boolean)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] = {
        val name        = path.lastOption.getOrElse("<unnamed>")
        val description = primitive.description
        val sourceError = (e: Throwable) =>
          Config.Error.SourceUnavailable(
            path,
            "There was a problem reading configuration from the console",
            Cause.fail(e)
          )

        for {
          _       <- Console.printLine(s"Please enter ${description} for property ${name}:").mapError(sourceError)
          line    <- Console.readLine.mapError(sourceError)
          results <- Flat.util.parsePrimitive(line, path, name, primitive, escapedSeqDelim, split)
        } yield results
      }

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        (for {
          _    <- Console.printLine(s"Enter the keys you want for the table ${path}, separated by commas:")
          keys <- Console.readLine.map(_.split(",").map(_.trim))
        } yield keys.toSet).mapError(e =>
          Config.Error
            .SourceUnavailable(path, "There was a problem reading configuration from the console", Cause.fail(e))
        )

      def load[A](path: Chunk[String], primitive: Config.Primitive[A])(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        load(path, primitive, true)
    })

  /**
   * The config provider that `ZIO.config` uses unless another one is set. It
   * reads each value from the environment variables, as `envProvider` does, and
   * when that fails, from the system properties, as `propsProvider` does. So
   * `Config.int("port").nested("http")` reads `HTTP_PORT`, then `http.port`.
   * When both fail, the error is the `Config.Error.Or` of the two errors.
   */
  lazy val defaultProvider: ConfigProvider =
    envProvider.orElse(propsProvider)

  /**
   * A config provider layer that loads configuration from environment
   * variables, using the `System` service of the current fiber.
   */
  lazy val env: ZLayer[Any, Nothing, ConfigProvider] =
    ZLayer.succeed(envProvider)

  /**
   * A config provider that loads configuration from environment variables,
   * using the `System` service of the current fiber.
   */
  lazy val envProvider: ConfigProvider =
    fromEnv()

  /**
   * A config provider that loads configuration from command-line arguments.
   * Keys should start with "-" or "--". Boolean flags can be specified as
   * "-flag" or "--flag". Key Value pairs can be specified as "--key=value" or
   * "--key value". Sequences can be specified as "--key value1 value2 ..." or
   * "--key=value1 --key=value2"
   *
   * Arguments before the first key are ignored. All leading dashes are removed
   * from a key, so `-port`, `--port` and `---port` name the same key; keys are
   * case-sensitive, and `pathDelim` separates nested names (`--db.port 5432`).
   * An argument that starts with `-` is read as a key, so `--offset -5` sets
   * `offset` to `true` and adds a key `5`, while `--offset=-5` sets `offset` to
   * `-5`. A key that is repeated or followed by several values has several
   * values: a sequence reads all of them, and a single config that is not a
   * sequence, such as `Config.string("host")`, reads the first. Inside a `zip`
   * (`++`), a single config that is not a sequence fails to load with
   * `MissingData` when its key has several values, unless the other side of the
   * zip is also a config that is not a sequence and reads as many values, for
   * example `The element at index 1 in a sequence at db was missing`. When a
   * sequence is loaded, each value is also split at `seqDelim`, or at `,` when
   * `seqDelim` is `None`.
   *
   * {{{
   * val args: ZIOAppArgs = ZIOAppArgs(Chunk("serve", "--host", "0.0.0.0", "--port=9000", "--verbose"))
   *
   * val settings: IO[Config.Error, (String, Int, Boolean)] =
   *   ConfigProvider.fromAppArgs(args).load(Config.string("host") ++ Config.int("port") ++ Config.boolean("verbose"))
   * // succeeds with (0.0.0.0,9000,true)
   * }}}
   */
  def fromAppArgs(args: ZIOAppArgs, pathDelim: String = ".", seqDelim: Option[String] = None): ConfigProvider = {
    val escapedPathDelim = java.util.regex.Pattern.quote(pathDelim)
    val escapedSeqDelim  = java.util.regex.Pattern.quote(seqDelim.getOrElse(","))

    def makePathString(path: Chunk[String]): String = path.mkString(pathDelim)

    def unmakePathString(pathString: String): Chunk[String] =
      Chunk.fromArray(pathString.split(escapedPathDelim))

    def isKeyValue(s: String): Boolean = s.startsWith("-")

    def splitAtEquals(text: String): (Option[String], Option[String]) = {
      val splitted = text.split("=", 2)
      splitted.headOption.filterNot(_.isEmpty) -> splitted.lift(1)
    }

    def stripKey(s: String): String = {
      val toRemove = '-'
      s.headOption match {
        case Some(c) if c == toRemove => stripKey(s.tail)
        case _                        => s
      }
    }

    sealed trait State
    object State {
      case object Initial                    extends State
      case class KeyOrSequence(key: String)  extends State
      case class ExpectingValue(key: String) extends State
    }

    def loop(args: List[String], state: State): List[(String, String)] =
      args match {
        case h :: t =>
          state match {
            case State.Initial =>
              if (isKeyValue(h))
                splitAtEquals(stripKey(h)) match {
                  case (Some(key), Some(value)) =>
                    (key, value) :: loop(t, State.KeyOrSequence(key))
                  case (Some(key), None) =>
                    loop(t, State.ExpectingValue(key))
                  case (None, _) =>
                    // First argument must be a valid key, dropping until a valid key is found
                    loop(t, State.Initial)
                }
              else
                // First argument is not a key, dropping until a valid key is found
                loop(t, State.Initial)
            case State.KeyOrSequence(previousKey) =>
              if (isKeyValue(h))
                splitAtEquals(stripKey(h)) match {
                  case (Some(key), Some(value)) =>
                    (key, value) :: loop(t, State.KeyOrSequence(key))
                  case (Some(key), None) =>
                    loop(t, State.ExpectingValue(key))
                  case (None, Some(value)) =>
                    (previousKey, value) :: loop(t, State.KeyOrSequence(previousKey))
                  case (None, None) =>
                    // no key or value, dropping
                    loop(t, State.KeyOrSequence(previousKey))
                }
              else
                (previousKey, h) :: loop(t, State.KeyOrSequence(previousKey))
            case State.ExpectingValue(key) =>
              if (isKeyValue(h))
                // a key is found, so no value for previous key
                // we add the previous with "true" value, assuming it's a boolean and continue with argument list.
                // This is to support boolean flags like -v, -h, etc.
                // Using state.Initial as adding multiple boolean values is not allowed.
                (key, "true") :: loop(args, State.Initial)
              else
                (key, h) :: loop(t, State.KeyOrSequence(key))

          }
        case Nil =>
          state match {
            case State.Initial             => Nil
            case State.KeyOrSequence(key)  => Nil
            case State.ExpectingValue(key) =>
              // we expected a value for the key, but no more arguments are left
              // so we add the key with "true" value, assuming it's a boolean
              // This is to support boolean flags like -v, -h, etc.
              List((key, "true"))
          }
      }

    lazy val map =
      loop(args.getArgs.toList, State.Initial)
        .groupBy(_._1)
        .mapValues(values => Chunk.fromIterable(values.map(_._2)))
        .toMap

    fromFlat(new Flat {
      val mapWithIndexSplit = splitIndexInKeys(map, unmakePathString, makePathString)

      override def load[A](path: Chunk[String], primitive: Config.Primitive[A], split: Boolean)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] = {
        val pathString = makePathString(path)
        val name       = path.lastOption.getOrElse("<unnamed>")
        val valueOpt   = mapWithIndexSplit.get(pathString)

        for {
          values <- ZIO
                      .fromOption(valueOpt)
                      .mapError(_ => Config.Error.MissingData(path, s"Expected ${pathString} to be set in arguments"))
          results <-
            ZIO.foreach(values)(value => Flat.util.parsePrimitive(value, path, name, primitive, escapedSeqDelim, split))
        } yield results.flatten
      }

      lazy val keyPaths = TreeSet.empty[String] ++ mapWithIndexSplit.keySet

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        ZIO.succeed {
          val pathString = if (path.nonEmpty) path.mkString("", pathDelim, pathDelim) else ""
          keyPaths
            .iteratorFrom(pathString)
            .takeWhile(_.startsWith(pathString))
            .flatMap(s => unmakePathString(s).slice(path.length, path.length + 1))
            .toSet
        }

      def load[A](path: Chunk[String], primitive: Config.Primitive[A])(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        load(path, primitive, seqDelim.isDefined)
    })
  }

  /**
   * Constructs a ConfigProvider that loads configuration information from
   * environment variables, using the `System` service of the current fiber and
   * the specified delimiter strings.
   *
   * It looks up a path as its names joined with `pathDelim` and converted to
   * upper case, after replacing `-` with `_` in each name:
   * `Config.int("port").nested("http-server")` reads `HTTP_SERVER_PORT`, and
   * `Config.string("apiKey")` reads `APIKEY`. When a sequence is loaded, a
   * value is split at `seqDelim`.
   */
  def fromEnv(pathDelim: String = "_", seqDelim: String = ","): ConfigProvider =
    fromFlat(new Flat {
      val sourceUnavailable = (path: Chunk[String]) =>
        (e: Throwable) =>
          Config.Error.SourceUnavailable(path, "There was a problem reading environment variables", Cause.fail(e))

      val escapedSeqDelim  = java.util.regex.Pattern.quote(seqDelim)
      val escapedPathDelim = java.util.regex.Pattern.quote(pathDelim)

      def makePathString(path: Chunk[String]): String = path.mkString(pathDelim).toUpperCase

      def unmakePathString(pathString: String): Chunk[String] =
        Chunk.fromArray(pathString.split(escapedPathDelim))

      override def load[A](path: Chunk[String], primitive: Config.Primitive[A], split: Boolean)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] = {
        val pathString = makePathString(path)
        val name       = path.lastOption.getOrElse("<unnamed>")

        for {
          valueOpt <- zio.System.env(pathString).mapError(sourceUnavailable(path))
          value <-
            ZIO
              .fromOption(valueOpt)
              .mapError(_ => Config.Error.MissingData(path, s"Expected ${pathString} to be set in the environment"))
          results <- Flat.util.parsePrimitive(value, path, name, primitive, escapedSeqDelim, split)
        } yield results
      }

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        zio.System.envs.map { envs =>
          val keyPaths = Chunk.fromIterable(envs.keys).map(_.toUpperCase).map(unmakePathString)

          keyPaths.filter(_.startsWith(path.map(_.toUpperCase))).map(_.drop(path.length).take(1)).flatten.toSet

        }.mapError(sourceUnavailable(path))

      def load[A](path: Chunk[String], primitive: Config.Primitive[A])(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        load(path, primitive, true)
    }).contramapPath(_.replaceAll("-", "_"))

  /**
   * Constructs a new ConfigProvider from a key/value (flat) provider, where
   * nesting is embedded into the string keys.
   */
  def fromFlat(flat: Flat): ConfigProvider =
    new ConfigProvider {

      import Config._

      def extend[A, B](leftDef: Int => A, rightDef: Int => B)(left: Chunk[A], right: Chunk[B]): (Chunk[A], Chunk[B]) = {
        val leftPad = Chunk.unfold(left.length) { index =>
          if (index >= right.length) None else Some(leftDef(index) -> (index + 1))
        }
        val rightPad = Chunk.unfold(right.length) { index =>
          if (index >= left.length) None else Some(rightDef(index) -> (index + 1))
        }

        val leftExtension  = left ++ leftPad
        val rightExtension = right ++ rightPad

        (leftExtension, rightExtension)
      }

      def returnEmptyListIfValueIsNil[A](
        prefix: Chunk[String],
        continue: ZIO[Any, Error, Chunk[Chunk[A]]]
      ): ZIO[Any, Error, Chunk[Chunk[A]]] =
        (for {
          possibleNil <- flat.load(prefix, Config.Text, split = false)
          result <- if (possibleNil.headOption.exists(string => string.toLowerCase().trim == "<nil>"))
                      ZIO.succeed(Chunk(Chunk.empty))
                    else continue
        } yield result).orElse(continue)

      // Some data of the element at `path` exists, so what it lacks isn't "missing data only" for the sequence or the
      // table around it: their `withDefault` or `optional` must not replace all the elements.
      def incompleteElement(path: Chunk[String])(error: Config.Error): Config.Error =
        if (error.isMissingDataOnly) error && Config.Error.InvalidData(path, "The data of an element is incomplete")
        else error

      // Whether any of the data that `config`, the element of a sequence, reads at `prefix` exists.
      def hasData(prefix: Chunk[String], config: Config[Any])(implicit trace: Trace): UIO[Boolean] =
        config match {
          case Fallback(first, second) => hasData(prefix, first) || hasData(prefix, second)
          case Described(config, _)    => hasData(prefix, config)
          case Lazy(thunk)             => hasData(prefix, thunk())
          case MapOrFail(original, _)  => hasData(prefix, original)
          case Nested(name, config)    => hasData(prefix :+ name, config)
          case Switch(config, map)     =>
            // When the discriminator uses its default, only the case that it selects can have data.
            hasData(prefix, config) || loop(prefix, config, split = true).foldZIO(
              _ => Exit.succeed(false),
              cases => ZIO.exists(cases)(map.get(_).fold[UIO[Boolean]](Exit.succeed(false))(hasData(prefix, _)))
            )
          case Zipped(left, right, _) => hasData(prefix, left) || hasData(prefix, right)
          case Constant(_)            => Exit.succeed(false)
          case table: Table[_]        => loop(prefix, table, split = true).fold(_ => true, _.exists(_.nonEmpty))
          case _: Sequence[_] | _: Primitive[_] =>
            loop(prefix, config, split = true).fold(error => !error.isMissingDataOnly, _ => true)
        }

      def loop[A](prefix: Chunk[String], config: Config[A], split: Boolean, patchTail: Boolean = true)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        config match {
          case fallback: Fallback[A] =>
            loop(prefix, fallback.first, split).catchAll(e1 =>
              if (fallback.condition(e1)) loop(prefix, fallback.second, split).catchAll(e2 => ZIO.fail(e1 || e2))
              else ZIO.fail(e1)
            )

          case Described(config, _) => loop(prefix, config, split)

          case Lazy(thunk) => loop(prefix, thunk(), split)

          case MapOrFail(original, f) =>
            loop(prefix, original, split).flatMap { as =>
              ZIO.foreach(as)(a => ZIO.fromEither(f(a)).mapError(_.prefixed(prefix)))
            }

          case Sequence(config) =>
            for {
              patchedPrefix <- ZIO.fromEither(flat.patch(prefix))
              indices <- flat
                           .enumerateChildren(patchedPrefix)
                           .flatMap(set => indicesFrom(set))

              values <-
                if (indices.isEmpty) {
                  returnEmptyListIfValueIsNil(
                    prefix = patchedPrefix,
                    continue = loop(prefix, config, split = true).map(Chunk(_)).flatMapError { error =>
                      if (error.isMissingDataOnly)
                        hasData(prefix, config).map(if (_) incompleteElement(prefix)(error) else error)
                      else Exit.succeed(error)
                    }
                  )
                } else
                  ZIO
                    .foreach(Chunk.fromIterable(indices)) { index =>
                      val path = prefix :+ BracketedIndex(index)
                      loop(path, config, split = true).mapError(incompleteElement(path))
                    }
                    .map { chunkChunk =>
                      val flattened = chunkChunk.flatten
                      if (flattened.isEmpty) Chunk(Chunk.empty)
                      else Chunk(flattened)
                    }
            } yield values

          case Nested(name, config) =>
            loop(prefix :+ name, config, split)

          case Switch(config, map) =>
            loop(prefix, config, split).flatMap { as =>
              ZIO
                .foreach(as) { a =>
                  map.get(a) match {
                    case Some(config) => loop(prefix, config, split)
                    case None         => ZIO.fail(Config.Error.InvalidData(prefix, s"Invalid case: ${a}"))
                  }
                }
                .map(_.flatten)
            }

          case table: Table[valueType] =>
            import table.valueConfig
            for {
              patchedPrefix <- ZIO.fromEither(flat.patch(prefix))
              keys          <- flat.enumerateChildren(patchedPrefix)
              values <- ZIO.foreach(Chunk.fromIterable(keys)) { key =>
                          val path = prefix :+ key
                          loop(path, valueConfig, split, patchTail = false).mapError(incompleteElement(path))
                        }
            } yield
              if (values.isEmpty) Chunk(Map.empty[String, valueType])
              else values.transpose.map(values => keys.zip(values).toMap)

          case zipped: Zipped[leftType, rightType, c] =>
            import zipped.{left, right, zippable}
            for {
              l <- loop(prefix, left, split).either
              r <- loop(prefix, right, split).either
              result <- (l, r) match {
                          case (Left(e1), Left(e2)) => ZIO.fail(e1 && e2)
                          case (Left(e1), Right(_)) => ZIO.fail(e1)
                          case (Right(_), Left(e2)) => ZIO.fail(e2)
                          // Same length: `extend` below would add no padding, so no element could fail,
                          // and zipping directly gives the same result.
                          case (Right(l), Right(r)) if l.length == r.length =>
                            ZIO.succeed(l.zipWith(r)(zippable.zip(_, _)))
                          case (Right(l), Right(r)) =>
                            val path = prefix.mkString(".")

                            def lfail(index: Int): Either[Config.Error, leftType] =
                              Left(
                                Config.Error.MissingData(
                                  prefix,
                                  s"The element at index ${index} in a sequence at ${path} was missing"
                                )
                              )

                            def rfail(index: Int): Either[Config.Error, rightType] =
                              Left(
                                Config.Error.MissingData(
                                  prefix,
                                  s"The element at index ${index} in a sequence at ${path} was missing"
                                )
                              )

                            val (ls, rs) = extend(lfail, rfail)(l.map(Right(_)), r.map(Right(_)))

                            ZIO.foreach(ls.zip(rs)) { case (l, r) =>
                              ZIO.fromEither(l).zipWith(ZIO.fromEither(r))(zippable.zip(_, _))
                            }
                        }
            } yield result

          case Constant(value) =>
            ZIO.succeed(Chunk(value))

          case Fail(message) =>
            ZIO.fail(Config.Error.MissingData(prefix, message))

          case primitive: Primitive[A] =>
            for {
              prefix <- if (patchTail) ZIO.fromEither(flat.patch(prefix))
                        else ZIO.fromEither(flat.patch(prefix.dropRight(1))).map(_ :+ prefix.last)
              vs <- flat.load(prefix, primitive, split)
              result <- if (vs.isEmpty)
                          ZIO.fail(primitive.missingError(prefix.lastOption.getOrElse("<n/a>")))
                        else ZIO.succeed(vs)
            } yield result
        }

      def load[A](config: Config[A])(implicit trace: Trace): IO[Config.Error, A] =
        loop(Chunk.empty, config, false).flatMap { chunk =>
          chunk.headOption match {
            case Some(a) => ZIO.succeed(a)
            case _ =>
              ZIO.fail(Config.Error.MissingData(Chunk.empty, s"Expected a single value having structure ${config}"))
          }
        }

      override def flatten: Flat = flat
    }

  /**
   * Constructs a ConfigProvider using a map and the specified delimiter string,
   * which determines how to split the keys in the map into path segments.
   *
   * Keys are case-sensitive, and a value that is not part of a sequence is read
   * unchanged. When a sequence is loaded, a value is split at `seqDelim` and
   * the whitespace around each part is removed, so `8080, 8081` gives two
   * values; indexed keys such as `ports[0]` and `ports[1]` also form a
   * sequence, and the value `<nil>` gives an empty one.
   */
  def fromMap(map: Map[String, String], pathDelim: String = ".", seqDelim: String = ","): ConfigProvider =
    fromFlat(new Flat {
      val escapedSeqDelim   = java.util.regex.Pattern.quote(seqDelim)
      val escapedPathDelim  = java.util.regex.Pattern.quote(pathDelim)
      val mapWithIndexSplit = splitIndexInKeys(map, unmakePathString, makePathString)

      def makePathString(path: Chunk[String]): String = path.mkString(pathDelim)

      def unmakePathString(pathString: String): Chunk[String] =
        Chunk.fromArray(pathString.split(escapedPathDelim))

      override def load[A](path: Chunk[String], primitive: Config.Primitive[A], split: Boolean)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] = {
        val pathString = makePathString(path)
        val name       = path.lastOption.getOrElse("<unnamed>")
        val valueOpt   = mapWithIndexSplit.get(pathString)

        for {
          value <- ZIO
                     .fromOption(valueOpt)
                     .mapError(_ => Config.Error.MissingData(path, s"Expected ${pathString} to be set in properties"))
          results <- Flat.util.parsePrimitive(value, path, name, primitive, escapedSeqDelim, split)
        } yield results
      }

      lazy val keyPaths = TreeSet.empty[String] ++ mapWithIndexSplit.keySet

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        ZIO.succeed {
          val pathString = if (path.nonEmpty) path.mkString("", pathDelim, pathDelim) else ""
          keyPaths
            .iteratorFrom(pathString)
            .takeWhile(_.startsWith(pathString))
            .flatMap(s => unmakePathString(s).slice(path.length, path.length + 1))
            .toSet
        }

      def load[A](path: Chunk[String], primitive: Config.Primitive[A])(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        load(path, primitive, true)
    })

  /**
   * Constructs a ConfigProvider that loads configuration information from
   * system properties, using the `System` service of the current fiber and the
   * specified delimiter strings.
   */
  def fromProps(pathDelim: String = ".", seqDelim: String = ","): ConfigProvider =
    fromFlat(new Flat {
      val sourceUnavailable = (path: Chunk[String]) =>
        (e: Throwable) => Config.Error.SourceUnavailable(path, "There was a problem reading properties", Cause.fail(e))

      val escapedSeqDelim  = java.util.regex.Pattern.quote(seqDelim)
      val escapedPathDelim = java.util.regex.Pattern.quote(pathDelim)

      def makePathString(path: Chunk[String]): String = path.mkString(pathDelim)

      def unmakePathString(pathString: String): Chunk[String] =
        Chunk.fromArray(pathString.split(escapedPathDelim))

      override def load[A](path: Chunk[String], primitive: Config.Primitive[A], split: Boolean)(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] = {
        val pathString = makePathString(path)
        val name       = path.lastOption.getOrElse("<unnamed>")

        for {
          valueOpt <- zio.System.property(pathString).mapError(sourceUnavailable(path))
          value <- ZIO
                     .fromOption(valueOpt)
                     .mapError(_ => Config.Error.MissingData(path, s"Expected ${pathString} to be set in properties"))
          results <- Flat.util.parsePrimitive(value, path, name, primitive, escapedSeqDelim, split)
        } yield results
      }

      def enumerateChildren(path: Chunk[String])(implicit trace: Trace): IO[Config.Error, Set[String]] =
        zio.System.properties.map { envs =>
          val keyPaths = Chunk.fromIterable(envs.keys).map(unmakePathString)

          keyPaths.filter(_.startsWith(path)).map(_.drop(path.length).take(1)).flatten.toSet
        }.mapError(sourceUnavailable(path))

      def load[A](path: Chunk[String], primitive: Config.Primitive[A])(implicit
        trace: Trace
      ): IO[Config.Error, Chunk[A]] =
        load(path, primitive, true)
    })

  /**
   * A config provider layer that loads configuration from system properties,
   * using the `System` service of the current fiber.
   */
  lazy val props: ZLayer[Any, Nothing, ConfigProvider] =
    ZLayer.succeed(propsProvider)

  /**
   * A configuration provider that loads configuration from system properties,
   * using the `System` service of the current fiber.
   */
  lazy val propsProvider: ConfigProvider =
    fromProps()

  private def indicesFrom(indices: Set[String]) =
    ZIO
      .foreach(indices) { index =>
        ZIO.fromOption(index match {
          case BracketedIndex(index) => Some(index)
          case _                     => None
        })
      }
      .mapBoth(_ => Chunk.empty, set => Chunk.fromIterable(set).sorted)
      .either
      .map(_.merge)

  private object BracketedIndex {
    private lazy val indexRegex = """(\[(\d+)\])""".stripMargin.r

    def apply(value: Int): String = s"[${value}]"

    def unapply(value: String): Option[Int] =
      for {
        regexMatched  <- indexRegex.findPrefixMatchOf(value).filter(_.group(0).nonEmpty)
        possibleIndex <- Option(regexMatched.group(2))
        index         <- Try(possibleIndex.toInt).toOption
      } yield index
  }

  private def splitIndexInKeys[V](
    map: Map[String, V],
    unmakePathString: String => Chunk[String],
    makePathString: Chunk[String] => String
  ): Map[String, V] =
    map.map { case (pathString, value) =>
      val keyWithIndex =
        for {
          key <- unmakePathString(pathString)
          keyWithIndex <-
            splitIndexFrom(key) match {
              case Some((key, index)) => Chunk(key, BracketedIndex(index))
              case None               => Chunk(key)
            }
        } yield keyWithIndex

      makePathString(keyWithIndex) -> value
    }

  private lazy val strIndexRegex = """(^.+)(\[(\d+)\])$""".stripMargin.r

  private def splitIndexFrom(key: String): Option[(String, Int)] =
    strIndexRegex
      .findPrefixMatchOf(key)
      .filter(_.group(0).nonEmpty)
      .flatMap { regexMatched =>
        val optionalString: Option[String] = Option(regexMatched.group(1))
          .flatMap(s => if (s.isEmpty) None else Some(s))

        val optionalIndex: Option[Int] = Option(regexMatched.group(3))
          .flatMap(s => if (s.isEmpty) None else Try(s.toInt).toOption)

        optionalString.flatMap(str => optionalIndex.map(ind => (str, ind)))
      }
}
