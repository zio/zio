/*
 * Copyright 2024-2024 Vincent Raman and the ZIO Contributors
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

package zio.test.junit

import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.{TestDescriptor, TestTag, UniqueId}
import zio.test.{TestAnnotation, TestAnnotationMap}

import java.util
import java.util.logging.Logger
import scala.jdk.CollectionConverters._

/**
 * The JUnit Platform descriptor of one ZIO test, whose display name is the test
 * label. Its tags are the `TestAnnotation.tagged` tags of the test that are
 * valid JUnit tag names, for example without spaces. Its source is the file and
 * line where the test is defined (from `TestAnnotation.trace`), or the spec
 * class when that location is missing.
 *
 * @param parent
 *   the parent descriptor
 * @param uniqueId
 *   the unique id of this descriptor
 * @param label
 *   the test label, used as the display name
 * @param testClass
 *   the spec class
 * @param annotations
 *   the annotations of the test
 */
class ZIOTestDescriptor(
  parent: TestDescriptor,
  uniqueId: UniqueId,
  label: String,
  testClass: Class[_],
  annotations: TestAnnotationMap
) extends AbstractTestDescriptor(uniqueId, label, ZIOTestSource(testClass, annotations)) {
  setParent(parent)

  /** Returns `TEST`. */
  override def getType: TestDescriptor.Type = TestDescriptor.Type.TEST

  /**
   * Returns the `TestAnnotation.tagged` tags of the test as JUnit tags. Leaves
   * out a tag that isn't a valid JUnit tag name, for example one that contains
   * a space, and logs a warning for it.
   */
  override def getTags: util.Set[TestTag] = tags

  private lazy val tags: util.Set[TestTag] = {
    val (valid, invalid) = annotations.get(TestAnnotation.tagged).partition(TestTag.isValid)
    invalid.foreach { tag =>
      ZIOTestDescriptor.logger.warning(
        s"JUnit doesn't allow the tag '$tag' of the test '$label', so the test can't be selected by it."
      )
    }
    valid.map(TestTag.create).asJava
  }
}

/** Constants of [[ZIOTestDescriptor]]. */
object ZIOTestDescriptor {

  /** The unique id segment type of test descriptors: `test`. */
  val segmentType = "test"

  private val logger = Logger.getLogger(classOf[ZIOTestDescriptor].getName)
}
