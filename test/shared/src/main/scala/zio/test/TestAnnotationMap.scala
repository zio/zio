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

import zio.stacktracer.TracingImplicits.disableAutoTrace

import scala.collection.immutable.Map

/**
 * An annotation map keeps track of annotations of different types.
 */
final class TestAnnotationMap private (private val map: Map[TestAnnotation[Any], AnyRef]) { self =>

  /**
   * Merges this map with `that`. For an annotation present in both, the values
   * are combined with the annotation's `combine` function, this map's value
   * first.
   */
  def ++(that: TestAnnotationMap): TestAnnotationMap =
    if (that.map.isEmpty) self
    else if (self.map.isEmpty) that
    else {
      val map0 = that.map.foldLeft(self.map) { case (acc, (k, v)) =>
        acc.updated(k, acc.get(k).fold(v)(k.combine(_, v).asInstanceOf[AnyRef]))
      }
      new TestAnnotationMap(map0)
    }

  /**
   * Returns a map in which `value` is combined with the current value of `key`
   * (its initial value when absent), using the annotation's `combine` function.
   */
  def annotate[V](key: TestAnnotation[V], value: V): TestAnnotationMap =
    update[V](key, key.combine(_, value))

  /**
   * Retrieves the annotation of the specified type, or its default value if
   * there is none.
   */
  def get[V](key: TestAnnotation[V]): V = {
    val value = map.getOrElse(key.asInstanceOf[TestAnnotation[Any]], TestAnnotationMap.Absent)
    if (value eq TestAnnotationMap.Absent) key.initial else value.asInstanceOf[V]
  }

  private def overwrite[V](key: TestAnnotation[V], value: V): TestAnnotationMap =
    new TestAnnotationMap(map.updated(key.asInstanceOf[TestAnnotation[Any]], value.asInstanceOf[AnyRef]))

  private def update[V](key: TestAnnotation[V], f: V => V): TestAnnotationMap =
    overwrite(key, f(get(key)))

  override def toString: String =
    map.toString
}

/**
 * Constructors of [[TestAnnotationMap]].
 */
object TestAnnotationMap {

  /**
   * Marks an absent key in `get`, so that a stored `null` stays
   * distinguishable.
   */
  private val Absent: AnyRef = new AnyRef

  /**
   * An empty annotation map.
   */
  val empty: TestAnnotationMap = new TestAnnotationMap(Map())
}
