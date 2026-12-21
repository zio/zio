package zio

/**
 * A `ZIOFunctionConstructor[In]` knows how to construct a `ZIO` value from a
 * function of type `In` that returns a `ZIO`. This allows the type of the `ZIO`
 * value constructed to depend on `In`.
 *
 * It is the implicit parameter of `ZIO.fromFunctionZIO`. Instances exist for
 * functions of 1 to 22 arguments: each argument is read from the environment by
 * its type, and the function's own environment `R` is added to the environment
 * of the result.
 *
 * {{{
 * val length: ZIO[String, Nothing, Int] =
 *   ZIO.fromFunctionZIO((s: String) => ZIO.succeed(s.length))
 *
 * val total: ZIO[Int with String, Nothing, Int] =
 *   ZIO.fromFunctionZIO((n: Int, s: String) => ZIO.succeed(n + s.length))
 * }}}
 */
sealed abstract class ZIOFunctionConstructor[In] {

  /**
   * The type of the `ZIO` value.
   */
  type Out

  /**
   * Constructs a `ZIO` value from the specified input.
   */
  def apply(in: In)(implicit trace: Trace): Out
}

/**
 * The instances of `ZIOFunctionConstructor`, for functions of 1 to 22
 * arguments.
 */
object ZIOFunctionConstructor {

  /** A `ZIOFunctionConstructor[In]` whose result type `Out` is `Out0`. */
  type WithOut[In, Out0] = ZIOFunctionConstructor[In] { type Out = Out0 }

  /**
   * Constructs a `ZIO` from a function of one argument that returns a `ZIO`.
   * The argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function1Constructor[A: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[A => ZIO[R, E, Z], ZIO[R with A, E, Z]] =
    new ZIOFunctionConstructor[A => ZIO[R, E, Z]] {
      type Out = ZIO[R with A, E, Z]
      def apply(f: A => ZIO[R, E, Z])(implicit trace: Trace): ZIO[R with A, E, Z] =
        ZIO.serviceWithZIO[A](f)
    }

  /**
   * Constructs a `ZIO` from a function of two arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function2Constructor[A: Tag, B: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B) => ZIO[R, E, Z], ZIO[R with A with B, E, Z]] =
    new ZIOFunctionConstructor[(A, B) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B, E, Z]
      def apply(f: (A, B) => ZIO[R, E, Z])(implicit trace: Trace): ZIO[R with A with B, E, Z] =
        ZIO.environmentWithZIO[A with B](env => f(env.get[A], env.get[B]))
    }

  /**
   * Constructs a `ZIO` from a function of three arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function3Constructor[A: Tag, B: Tag, C: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B, C) => ZIO[R, E, Z], ZIO[R with A with B with C, E, Z]] =
    new ZIOFunctionConstructor[(A, B, C) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C, E, Z]
      def apply(f: (A, B, C) => ZIO[R, E, Z])(implicit trace: Trace): ZIO[R with A with B with C, E, Z] =
        ZIO.environmentWithZIO[A with B with C](env => f(env.get[A], env.get[B], env.get[C]))
    }

  /**
   * Constructs a `ZIO` from a function of four arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function4Constructor[A: Tag, B: Tag, C: Tag, D: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B, C, D) => ZIO[R, E, Z], ZIO[R with A with B with C with D, E, Z]] =
    new ZIOFunctionConstructor[(A, B, C, D) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D, E, Z]
      def apply(f: (A, B, C, D) => ZIO[R, E, Z])(implicit trace: Trace): ZIO[R with A with B with C with D, E, Z] =
        ZIO.environmentWithZIO[A with B with C with D](env => f(env.get[A], env.get[B], env.get[C], env.get[D]))
    }

  /**
   * Constructs a `ZIO` from a function of five arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function5Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B, C, D, F) => ZIO[R, E, Z], ZIO[
      R with A with B with C with D with F,
      E,
      Z
    ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F, E, Z]
      def apply(
        f: (A, B, C, D, F) => ZIO[R, E, Z]
      )(implicit trace: Trace): ZIO[R with A with B with C with D with F, E, Z] =
        ZIO.environmentWithZIO[A with B with C with D with F](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F])
        )
    }

  /**
   * Constructs a `ZIO` from a function of six arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function6Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B, C, D, F, G) => ZIO[R, E, Z], ZIO[
      R with A with B with C with D with F with G,
      E,
      Z
    ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G, E, Z]
      def apply(
        f: (A, B, C, D, F, G) => ZIO[R, E, Z]
      )(implicit trace: Trace): ZIO[R with A with B with C with D with F with G, E, Z] =
        ZIO.environmentWithZIO[A with B with C with D with F with G](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G])
        )
    }

  /**
   * Constructs a `ZIO` from a function of seven arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function7Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, R, E, Z]
    : ZIOFunctionConstructor.WithOut[(A, B, C, D, F, G, H) => ZIO[R, E, Z], ZIO[
      R with A with B with C with D with F with G with H,
      E,
      Z
    ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H, E, Z]
      def apply(
        f: (A, B, C, D, F, G, H) => ZIO[R, E, Z]
      )(implicit trace: Trace): ZIO[R with A with B with C with D with F with G with H, E, Z] =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 8 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function8Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, I: Tag, R, E, Z]: WithOut[
    (A, B, C, D, F, G, H, I) => ZIO[R, E, Z],
    ZIO[R with A with B with C with D with F with G with H with I, E, Z]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H], env.get[I])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 9 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function9Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, I: Tag, J: Tag, R, E, Z]
    : WithOut[(A, B, C, D, F, G, H, I, J) => ZIO[R, E, Z], ZIO[
      R with A with B with C with D with F with G with H with I with J,
      E,
      Z
    ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I with J, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I with J](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H], env.get[I], env.get[J])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 10 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function10Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I with J with K, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I with J with K](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 11 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function11Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I with J with K with L, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I with J with K with L](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 12 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function12Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L with M,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I with J with K with L with M, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I with J with K with L with M](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 13 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function13Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L with M with N,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N) => ZIO[R, E, Z]] {
      type Out = ZIO[R with A with B with C with D with F with G with H with I with J with K with L with M with N, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[A with B with C with D with F with G with H with I with J with K with L with M with N](
          env =>
            f(
              env.get[A],
              env.get[B],
              env.get[C],
              env.get[D],
              env.get[F],
              env.get[G],
              env.get[H],
              env.get[I],
              env.get[J],
              env.get[K],
              env.get[L],
              env.get[M],
              env.get[N]
            )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 14 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function14Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L with M with N with O,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O) => ZIO[R, E, Z]] {
      type Out =
        ZIO[R with A with B with C with D with F with G with H with I with J with K with L with M with N with O, E, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B with C with D with F with G with H with I with J with K with L with M with N with O
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 15 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function15Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L with M with N with O with P,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A with B with C with D with F with G with H with I with J with K with L with M with N with O with P,
        E,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B with C with D with F with G with H with I with J with K with L with M with N with O with P
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 16 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function16Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => ZIO[R, E, Z], ZIO[
    R with A with B with C with D with F with G with H with I with J with K with L with M with N with O with P with Q,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q,
        E,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B with C with D with F with G with H with I with J with K with L with M with N with O with P with Q
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 17 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function17Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    R,
    E,
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => ZIO[R, E, Z], ZIO[
    R with A
      with B
      with C
      with D
      with F
      with G
      with H
      with I
      with J
      with K
      with L
      with M
      with N
      with O
      with P
      with Q
      with S,
    E,
    Z
  ]] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S,
        E,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 18 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function18Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    T: Tag,
    R,
    E,
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => ZIO[R, E, Z],
    ZIO[
      R with A
        with B
        with C
        with D
        with F
        with G
        with H
        with I
        with J
        with K
        with L
        with M
        with N
        with O
        with P
        with Q
        with S
        with T,
      E,
      Z
    ]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S
          with T,
        E,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => ZIO[R, E, Z])(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
            with T
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S],
            env.get[T]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 19 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function19Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    T: Tag,
    U: Tag,
    R,
    E,
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => ZIO[R, E, Z],
    ZIO[
      R with A
        with B
        with C
        with D
        with F
        with G
        with H
        with I
        with J
        with K
        with L
        with M
        with N
        with O
        with P
        with Q
        with S
        with T
        with U,
      E,
      Z
    ]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S
          with T
          with U,
        E,
        Z
      ]
      def apply(
        f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => ZIO[R, E, Z]
      )(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
            with T
            with U
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S],
            env.get[T],
            env.get[U]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 20 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function20Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    T: Tag,
    U: Tag,
    V: Tag,
    R,
    E,
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => ZIO[R, E, Z],
    ZIO[
      R with A
        with B
        with C
        with D
        with F
        with G
        with H
        with I
        with J
        with K
        with L
        with M
        with N
        with O
        with P
        with Q
        with S
        with T
        with U
        with V,
      E,
      Z
    ]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S
          with T
          with U
          with V,
        E,
        Z
      ]
      def apply(
        f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => ZIO[R, E, Z]
      )(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
            with T
            with U
            with V
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S],
            env.get[T],
            env.get[U],
            env.get[V]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 21 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function21Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    T: Tag,
    U: Tag,
    V: Tag,
    W: Tag,
    R,
    E,
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => ZIO[R, E, Z],
    ZIO[
      R with A
        with B
        with C
        with D
        with F
        with G
        with H
        with I
        with J
        with K
        with L
        with M
        with N
        with O
        with P
        with Q
        with S
        with T
        with U
        with V
        with W,
      E,
      Z
    ]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S
          with T
          with U
          with V
          with W,
        E,
        Z
      ]
      def apply(
        f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => ZIO[R, E, Z]
      )(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
            with T
            with U
            with V
            with W
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S],
            env.get[T],
            env.get[U],
            env.get[V],
            env.get[W]
          )
        )
    }

  /**
   * Constructs a `ZIO` from a function of 22 arguments that returns a `ZIO`.
   * Each argument is the service of its type read from the environment, and the
   * environment `R` of the returned `ZIO` is added to the result.
   */
  implicit def function22Constructor[
    A: Tag,
    B: Tag,
    C: Tag,
    D: Tag,
    F: Tag,
    G: Tag,
    H: Tag,
    I: Tag,
    J: Tag,
    K: Tag,
    L: Tag,
    M: Tag,
    N: Tag,
    O: Tag,
    P: Tag,
    Q: Tag,
    S: Tag,
    T: Tag,
    U: Tag,
    V: Tag,
    W: Tag,
    X: Tag,
    R,
    E,
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => ZIO[R, E, Z],
    ZIO[
      R with A
        with B
        with C
        with D
        with F
        with G
        with H
        with I
        with J
        with K
        with L
        with M
        with N
        with O
        with P
        with Q
        with S
        with T
        with U
        with V
        with W
        with X,
      E,
      Z
    ]
  ] =
    new ZIOFunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => ZIO[R, E, Z]] {
      type Out = ZIO[
        R with A
          with B
          with C
          with D
          with F
          with G
          with H
          with I
          with J
          with K
          with L
          with M
          with N
          with O
          with P
          with Q
          with S
          with T
          with U
          with V
          with W
          with X,
        E,
        Z
      ]
      def apply(
        f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => ZIO[R, E, Z]
      )(implicit trace: Trace): Out =
        ZIO.environmentWithZIO[
          A with B
            with C
            with D
            with F
            with G
            with H
            with I
            with J
            with K
            with L
            with M
            with N
            with O
            with P
            with Q
            with S
            with T
            with U
            with V
            with W
            with X
        ](env =>
          f(
            env.get[A],
            env.get[B],
            env.get[C],
            env.get[D],
            env.get[F],
            env.get[G],
            env.get[H],
            env.get[I],
            env.get[J],
            env.get[K],
            env.get[L],
            env.get[M],
            env.get[N],
            env.get[O],
            env.get[P],
            env.get[Q],
            env.get[S],
            env.get[T],
            env.get[U],
            env.get[V],
            env.get[W],
            env.get[X]
          )
        )
    }
}
