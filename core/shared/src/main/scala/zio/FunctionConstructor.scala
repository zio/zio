package zio

/**
 * A `FunctionConstructor[In]` knows how to construct a `ZIO` value from a
 * function of type `In`. This allows the type of the `ZIO` value constructed to
 * depend on `In`.
 *
 * It is the implicit parameter of `ZIO.fromFunction`. Instances exist for
 * functions of 1 to 22 arguments: each argument is read from the environment by
 * its type, and the result is the value of the function.
 *
 * {{{
 * val length: ZIO[String, Nothing, Int] =
 *   ZIO.fromFunction((s: String) => s.length)
 *
 * val total: ZIO[Int with String, Nothing, Int] =
 *   ZIO.fromFunction((n: Int, s: String) => n + s.length)
 * }}}
 */
sealed abstract class FunctionConstructor[In] {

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
 * The instances of `FunctionConstructor`, for functions of 1 to 22 arguments.
 */
object FunctionConstructor {

  /** A `FunctionConstructor[In]` whose result type `Out` is `Out0`. */
  type WithOut[In, Out0] = FunctionConstructor[In] { type Out = Out0 }

  /**
   * Constructs a `ZIO` from a function of one argument. The argument is the
   * service of its type read from the environment.
   */
  implicit def function1Constructor[A: Tag, Z]: FunctionConstructor.WithOut[A => Z, ZIO[A, Nothing, Z]] =
    new FunctionConstructor[A => Z] {
      type Out = ZIO[A, Nothing, Z]
      def apply(f: A => Z)(implicit trace: Trace): ZIO[A, Nothing, Z] =
        ZIO.serviceWith[A](f)
    }

  /**
   * Constructs a `ZIO` from a function of two arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function2Constructor[A: Tag, B: Tag, Z]
    : FunctionConstructor.WithOut[(A, B) => Z, ZIO[A with B, Nothing, Z]] =
    new FunctionConstructor[(A, B) => Z] {
      type Out = ZIO[A with B, Nothing, Z]
      def apply(f: (A, B) => Z)(implicit trace: Trace): ZIO[A with B, Nothing, Z] =
        ZIO.environmentWith[A with B](env => f(env.get[A], env.get[B]))
    }

  /**
   * Constructs a `ZIO` from a function of three arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function3Constructor[A: Tag, B: Tag, C: Tag, Z]
    : FunctionConstructor.WithOut[(A, B, C) => Z, ZIO[A with B with C, Nothing, Z]] =
    new FunctionConstructor[(A, B, C) => Z] {
      type Out = ZIO[A with B with C, Nothing, Z]
      def apply(f: (A, B, C) => Z)(implicit trace: Trace): ZIO[A with B with C, Nothing, Z] =
        ZIO.environmentWith[A with B with C](env => f(env.get[A], env.get[B], env.get[C]))
    }

  /**
   * Constructs a `ZIO` from a function of four arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function4Constructor[A: Tag, B: Tag, C: Tag, D: Tag, Z]
    : FunctionConstructor.WithOut[(A, B, C, D) => Z, ZIO[A with B with C with D, Nothing, Z]] =
    new FunctionConstructor[(A, B, C, D) => Z] {
      type Out = ZIO[A with B with C with D, Nothing, Z]
      def apply(f: (A, B, C, D) => Z)(implicit trace: Trace): ZIO[A with B with C with D, Nothing, Z] =
        ZIO.environmentWith[A with B with C with D](env => f(env.get[A], env.get[B], env.get[C], env.get[D]))
    }

  /**
   * Constructs a `ZIO` from a function of five arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function5Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, Z]
    : FunctionConstructor.WithOut[(A, B, C, D, F) => Z, ZIO[
      A with B with C with D with F,
      Nothing,
      Z
    ]] =
    new FunctionConstructor[(A, B, C, D, F) => Z] {
      type Out = ZIO[A with B with C with D with F, Nothing, Z]
      def apply(
        f: (A, B, C, D, F) => Z
      )(implicit trace: Trace): ZIO[A with B with C with D with F, Nothing, Z] =
        ZIO.environmentWith[A with B with C with D with F](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F])
        )
    }

  /**
   * Constructs a `ZIO` from a function of six arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function6Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, Z]
    : FunctionConstructor.WithOut[(A, B, C, D, F, G) => Z, ZIO[
      A with B with C with D with F with G,
      Nothing,
      Z
    ]] =
    new FunctionConstructor[(A, B, C, D, F, G) => Z] {
      type Out = ZIO[A with B with C with D with F with G, Nothing, Z]
      def apply(
        f: (A, B, C, D, F, G) => Z
      )(implicit trace: Trace): ZIO[A with B with C with D with F with G, Nothing, Z] =
        ZIO.environmentWith[A with B with C with D with F with G](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G])
        )
    }

  /**
   * Constructs a `ZIO` from a function of seven arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function7Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, Z]
    : FunctionConstructor.WithOut[(A, B, C, D, F, G, H) => Z, ZIO[
      A with B with C with D with F with G with H,
      Nothing,
      Z
    ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H, Nothing, Z]
      def apply(
        f: (A, B, C, D, F, G, H) => Z
      )(implicit trace: Trace): ZIO[A with B with C with D with F with G with H, Nothing, Z] =
        ZIO.environmentWith[A with B with C with D with F with G with H](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 8 arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function8Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, I: Tag, Z]
    : WithOut[(A, B, C, D, F, G, H, I) => Z, ZIO[A with B with C with D with F with G with H with I, Nothing, Z]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H], env.get[I])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 9 arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function9Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, I: Tag, J: Tag, Z]: WithOut[
    (A, B, C, D, F, G, H, I, J) => Z,
    ZIO[A with B with C with D with F with G with H with I with J, Nothing, Z]
  ] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I with J, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I with J](env =>
          f(env.get[A], env.get[B], env.get[C], env.get[D], env.get[F], env.get[G], env.get[H], env.get[I], env.get[J])
        )
    }

  /**
   * Constructs a `ZIO` from a function of 10 arguments. Each argument is the
   * service of its type read from the environment.
   */
  implicit def function10Constructor[A: Tag, B: Tag, C: Tag, D: Tag, F: Tag, G: Tag, H: Tag, I: Tag, J: Tag, K: Tag, Z]
    : WithOut[(A, B, C, D, F, G, H, I, J, K) => Z, ZIO[
      A with B with C with D with F with G with H with I with J with K,
      Nothing,
      Z
    ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I with J with K, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I with J with K](env =>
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
   * Constructs a `ZIO` from a function of 11 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I with J with K with L, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I with J with K with L](env =>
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
   * Constructs a `ZIO` from a function of 12 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I with J with K with L with M, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I with J with K with L with M](env =>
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
   * Constructs a `ZIO` from a function of 13 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M with N,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N) => Z] {
      type Out = ZIO[A with B with C with D with F with G with H with I with J with K with L with M with N, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[A with B with C with D with F with G with H with I with J with K with L with M with N](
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
   * Constructs a `ZIO` from a function of 14 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M with N with O,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O) => Z] {
      type Out =
        ZIO[A with B with C with D with F with G with H with I with J with K with L with M with N with O, Nothing, Z]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 15 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M with N with O with P,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => Z] {
      type Out = ZIO[
        A with B with C with D with F with G with H with I with J with K with L with M with N with O with P,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 16 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M with N with O with P with Q,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => Z] {
      type Out = ZIO[
        A with B with C with D with F with G with H with I with J with K with L with M with N with O with P with Q,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 17 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => Z, ZIO[
    A with B with C with D with F with G with H with I with J with K with L with M with N with O with P with Q with S,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => Z] {
      type Out = ZIO[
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
          with S,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 18 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => Z, ZIO[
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
      with T,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => Z] {
      type Out = ZIO[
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
          with T,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 19 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => Z, ZIO[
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
      with U,
    Nothing,
    Z
  ]] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => Z] {
      type Out = ZIO[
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
          with U,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 20 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => Z,
    ZIO[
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
        with V,
      Nothing,
      Z
    ]
  ] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => Z] {
      type Out = ZIO[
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
          with V,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 21 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => Z,
    ZIO[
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
        with W,
      Nothing,
      Z
    ]
  ] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => Z] {
      type Out = ZIO[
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
          with W,
        Nothing,
        Z
      ]
      def apply(f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W) => Z)(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
   * Constructs a `ZIO` from a function of 22 arguments. Each argument is the
   * service of its type read from the environment.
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
    Z
  ]: WithOut[
    (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => Z,
    ZIO[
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
        with X,
      Nothing,
      Z
    ]
  ] =
    new FunctionConstructor[(A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => Z] {
      type Out = ZIO[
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
          with X,
        Nothing,
        Z
      ]
      def apply(
        f: (A, B, C, D, F, G, H, I, J, K, L, M, N, O, P, Q, S, T, U, V, W, X) => Z
      )(implicit trace: Trace): Out =
        ZIO.environmentWith[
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
