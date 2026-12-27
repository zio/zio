/*
 * Copyright 2019-2024 John A. De Goes and the ZIO Contributors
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

package zio.test

import scala.annotation.implicitNotFound

/**
 * A value of type `Eql[A, B]` provides implicit evidence that two values with
 * types `A` and `B` could potentially be equal, that is, that `A` is a subtype
 * of `B` or `B` is a subtype of `A`. `equalTo` and the assertions that compare
 * elements, such as `hasSameElements` and `contains`, ask for one, so comparing
 * values of unrelated types does not compile.
 */
@implicitNotFound(
  "This operation assumes that values of types ${A} and ${B} could " +
    "potentially be equal. However, ${A} and ${B} are unrelated types, so " +
    "they cannot be equal."
)
sealed abstract class Eql[A, B]

/**
 * Provides `Eql[A, B]` when `A` is a subtype of `B` or `B` is a subtype of `A`.
 *
 * `B`, the type of the checked value, is not inferred yet when the compiler
 * looks for an `Eql[A, B]`: it can still be widened to a supertype of any `A`,
 * such as `Any`. Each instance fixes one of the two types with [[Eql.Fixed]]
 * before it compares them.
 */
object Eql extends EqlLowPriority {

  /**
   * Provides `Eql[A, B]` when `B` is a subtype of `A`. When nothing constrains
   * `B`, it becomes `A`.
   */
  given eqlSubtype2[A, B](using Fixed[A])(using B <:< A): Eql[A, B] = instance.asInstanceOf[Eql[A, B]]

  /**
   * Looking for a `Fixed[A]` makes the compiler choose `A`, the most specific
   * type that the code seen so far allows: an instance that is a `transparent
   * inline` method needs types that are fully known.
   */
  sealed abstract class Fixed[A]

  /** Provides `Fixed[A]` for any `A`. */
  object Fixed {
    private val instance: Fixed[Any] = new Fixed[Any] {}

    transparent inline given fixed[A]: Fixed[A] = make[A]

    /**
     * Returns a `Fixed[A]`. The code of `fixed` calls it where it is inlined.
     */
    def make[A]: Fixed[A] = instance.asInstanceOf[Fixed[A]]
  }
}

private[test] sealed abstract class EqlLowPriority {
  protected val instance: Eql[Any, Any] = new Eql[Any, Any] {}

  /**
   * Provides `Eql[A, B]` when `A` is a subtype of `B`.
   */
  given eqlSubtype1[A, B](using Eql.Fixed[B])(using A <:< B): Eql[A, B] = instance.asInstanceOf[Eql[A, B]]
}
