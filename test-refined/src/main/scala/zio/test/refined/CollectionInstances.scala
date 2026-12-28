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

import eu.timepit.refined.api.Refined
import eu.timepit.refined.collection.{NonEmpty, Size}
import zio.test.Gen.{listOfN, vectorOfN}
import zio.test.magnolia.DeriveGen
import zio.test.Gen
import zio.{Chunk, NonEmptyChunk}

/**
 * Brings the instances of `CollectionInstances` into scope: `import
 * zio.test.refined.collection._`.
 */
object collection extends CollectionInstances

/**
 * Instances for refined `Chunk`, `NonEmptyChunk`, `List` and `Vector` values:
 * the `NonEmpty` predicate and the `Size[P]` predicate.
 *
 * The `Size[P]` instances draw the collection size from the generator of `Int
 * Refined P`, so a size generator without a small upper bound, such as the one
 * for `Greater[N]` (up to `Int.MaxValue`), gives very large collections.
 */
trait CollectionInstances {

  /**
   * A generator of `NonEmptyChunk[T] Refined NonEmpty` built with
   * `Gen.chunkOf1`: at least one element, taken from `genT`.
   */
  def nonEmptyChunkRefinedGen[R, T](implicit
    genT: Gen[R, T]
  ): Gen[R, Refined[NonEmptyChunk[T], NonEmpty]] =
    Gen.chunkOf1(genT).map(Refined.unsafeApply)

  /**
   * A generator of `List[T] Refined NonEmpty` built with `Gen.listOf1`: at
   * least one element, taken from `genT`.
   */
  def nonEmptyListRefinedGen[R, T](implicit
    genT: Gen[R, T]
  ): Gen[R, Refined[List[T], NonEmpty]] = Gen.listOf1(genT).map(Refined.unsafeApply)

  /**
   * A generator of `Vector[T] Refined NonEmpty` built with `Gen.vectorOf1`: at
   * least one element, taken from `genT`.
   */
  def nonEmptyVectorRefinedGen[R, T](implicit
    genT: Gen[R, T]
  ): Gen[R, Refined[Vector[T], NonEmpty]] = Gen.vectorOf1(genT).map(Refined.unsafeApply)

  /**
   * A generator of `Chunk[T] Refined Size[P]`. The collection has the size
   * drawn from `sizeGen`, or is empty when that size is zero or negative, and
   * the elements come from `genT`. The result satisfies `Size[P]` when the
   * values of `sizeGen` are non-negative and satisfy `P`.
   */
  def sizedChunkRefinedGen[R, T, P](implicit
    genT: Gen[R, T],
    sizeGen: Gen[R, Refined[Int, P]]
  ): Gen[R, Refined[Chunk[T], Size[P]]] =
    sizeGen.flatMap { n =>
      Gen.chunkOfN(n.value)(genT)
    }.map(r => Refined.unsafeApply(r))

  /**
   * A generator of `List[T] Refined Size[P]`. The collection has the size drawn
   * from `sizeGen`, or is empty when that size is zero or negative, and the
   * elements come from `genT`. The result satisfies `Size[P]` when the values
   * of `sizeGen` are non-negative and satisfy `P`.
   */
  def listSizeRefinedGen[R, T, P](implicit
    genT: Gen[R, T],
    sizeGen: Gen[R, Refined[Int, P]]
  ): Gen[R, Refined[List[T], Size[P]]] =
    sizeGen.flatMap { n =>
      listOfN(n.value)(genT)
    }.map(Refined.unsafeApply)

  /**
   * A generator of `Vector[T] Refined Size[P]`. The collection has the size
   * drawn from `sizeGen`, or is empty when that size is zero or negative, and
   * the elements come from `genT`. The result satisfies `Size[P]` when the
   * values of `sizeGen` are non-negative and satisfy `P`.
   */
  def vectorSizeRefinedGen[R, T, P](implicit
    genT: Gen[R, T],
    sizeGen: Gen[R, Refined[Int, P]]
  ): Gen[R, Refined[Vector[T], Size[P]]] = sizeGen.flatMap { n =>
    vectorOfN(n.value)(genT)
  }.map(Refined.unsafeApply)

  /**
   * The implicit `DeriveGen` for `NonEmptyChunk[T] Refined NonEmpty`; it wraps
   * `nonEmptyChunkRefinedGen`. The elements come from the `DeriveGen` of `T`.
   */
  implicit def nonEmptyChunkRefinedDeriveGen[C, T](implicit
    deriveGenT: DeriveGen[T]
  ): DeriveGen[Refined[NonEmptyChunk[T], NonEmpty]] =
    DeriveGen.instance(
      nonEmptyChunkRefinedGen(deriveGenT.derive)
    )

  /**
   * The implicit `DeriveGen` for `List[T] Refined NonEmpty`; it wraps
   * `nonEmptyListRefinedGen`. The elements come from the `DeriveGen` of `T`.
   */
  implicit def nonEmptyListRefinedDeriveGen[T](implicit
    deriveGenT: DeriveGen[T]
  ): DeriveGen[Refined[List[T], NonEmpty]] = DeriveGen.instance(
    nonEmptyListRefinedGen(deriveGenT.derive)
  )

  /**
   * The implicit `DeriveGen` for `Vector[T] Refined NonEmpty`; it wraps
   * `nonEmptyVectorRefinedGen`. The elements come from the `DeriveGen` of `T`.
   */
  implicit def nonEmptyVectorRefinedDeriveGen[T](implicit
    deriveGenT: DeriveGen[T]
  ): DeriveGen[Refined[Vector[T], NonEmpty]] =
    DeriveGen.instance(
      nonEmptyVectorRefinedGen(deriveGenT.derive)
    )

  /**
   * The implicit `DeriveGen` for `Chunk[T] Refined Size[P]`; it wraps
   * `sizedChunkRefinedGen`. The elements come from the `DeriveGen` of `T` and
   * the size from the `DeriveGen` of `Int Refined P`.
   */
  implicit def sizedChunkRefinedDeriveGen[T, P](implicit
    deriveGenT: DeriveGen[T],
    deriveGenSize: DeriveGen[Refined[Int, P]]
  ): DeriveGen[Refined[Chunk[T], Size[P]]] =
    DeriveGen.instance(
      sizedChunkRefinedGen(deriveGenT.derive, deriveGenSize.derive)
    )

  /**
   * The implicit `DeriveGen` for `List[T] Refined Size[P]`; it wraps
   * `listSizeRefinedGen`. The elements come from the `DeriveGen` of `T` and the
   * size from the `DeriveGen` of `Int Refined P`.
   */
  implicit def listSizeRefinedDeriveGen[T, P](implicit
    deriveGenT: DeriveGen[T],
    deriveGenSize: DeriveGen[Refined[Int, P]]
  ): DeriveGen[Refined[List[T], Size[P]]] =
    DeriveGen.instance(
      listSizeRefinedGen(deriveGenT.derive, deriveGenSize.derive)
    )

  /**
   * The implicit `DeriveGen` for `Vector[T] Refined Size[P]`; it wraps
   * `vectorSizeRefinedGen`. The elements come from the `DeriveGen` of `T` and
   * the size from the `DeriveGen` of `Int Refined P`.
   */
  implicit def vectorSizeRefinedDeriveGen[T, P](implicit
    deriveGenT: DeriveGen[T],
    deriveGenSize: DeriveGen[Refined[Int, P]]
  ): DeriveGen[Refined[Vector[T], Size[P]]] =
    DeriveGen.instance(
      vectorSizeRefinedGen(deriveGenT.derive, deriveGenSize.derive)
    )
}
