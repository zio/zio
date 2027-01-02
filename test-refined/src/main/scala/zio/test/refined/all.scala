/*
 * Copyright 2021-2024 John A. De Goes and the ZIO Contributors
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

package zio.test.refined

import zio.test.refined.types.AllTypesInstances

/**
 * Brings the implicit `DeriveGen` instances of this module into scope. `import
 * zio.test.refined.all._` lets `DeriveGen` derive generators for refined types
 * such as `Int Refined Greater[N]`, `Char Refined Digit`, `List[A] Refined
 * NonEmpty`, `Refined[T, A Or B]`, `Refined[T, Equal[U]]` and the aliases of
 * `eu.timepit.refined.types` (for example `PosInt`, `NonEmptyString`, `Month`
 * and `MD5`). The `*Gen` members (for example `intGreaterThanGen`) return plain
 * `Gen` values, and the implicit members wrap them as `DeriveGen`.
 *
 * For `String Refined StartsWith[S]` and `String Refined EndsWith[S]` the
 * implicit search uses the plain instance on Scala 2, so a generated string can
 * be only `S`. It finds no instance on Scala 3; call a `*Gen` member such as
 * `startsWithStringGen` there.
 *
 * On Scala 3, implicit search does not find the instances whose bound is a
 * literal type, such as `Int Refined Greater[5]`, `Refined[Int, Equal[3]]` and
 * `FiniteString[5]`; the aliases with fixed predicates, such as `PosInt`,
 * `NonEmptyString` and `Month`, work on Scala 2 and Scala 3.
 *
 * The generators build the refined value with `Refined.unsafeApply`, so the
 * predicate is not checked. The documentation of each member gives the range or
 * shape it produces.
 *
 * {{{
 * import eu.timepit.refined.types.numeric.PosInt
 * import zio.test._
 * import zio.test.magnolia.DeriveGen
 * import zio.test.refined.all._
 *
 * val spec: Spec[Any, Nothing] =
 *   test("a PosInt is positive") {
 *     check(DeriveGen[PosInt])(n => assertTrue(n.value > 0))
 *   }
 * }}}
 */
object all
    extends BooleanInstances
    with CharInstances
    with CollectionInstances
    with GenericInstances
    with PrioritizedStringInstances
    with NumericInstances
    with AllTypesInstances
