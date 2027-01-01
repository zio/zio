package zio.test.junit

import org.junit.platform.engine.{TestDescriptor, UniqueId}
import zio.test._

import scala.jdk.OptionConverters._

object ZIOTestClassRunnerSpec extends ZIOSpecDefault {

  private val testClass: Class[_] = getClass

  private def rootDescriptor(uniqueId: UniqueId): TestDescriptor =
    new ZIOSuiteTestDescriptor(null, uniqueId, uniqueId.getLastSegment.getValue, testClass)

  private def suiteDescriptor(parent: TestDescriptor, uniqueId: UniqueId): TestDescriptor = {
    val suite = new ZIOSuiteTestDescriptor(parent, uniqueId, uniqueId.getLastSegment.getValue, testClass)
    parent.addChild(suite)
    suite
  }

  private def testDescriptor(parent: TestDescriptor, uniqueId: UniqueId): TestDescriptor = {
    val test =
      new ZIOTestDescriptor(parent, uniqueId, uniqueId.getLastSegment.getValue, testClass, TestAnnotationMap.empty)
    parent.addChild(test)
    test
  }

  def spec = suite("ZIOTestClassRunnerSpec")(
    suite(".indexByUniqueId")(
      test("finds every descriptor of the tree by its unique id") {
        val rootId = UniqueId.forEngine("zio").append(ZIOTestClassDescriptor.segmentType, "Spec")
        val root   = rootDescriptor(rootId)
        val outer  = suiteDescriptor(root, rootId.append(ZIOSuiteTestDescriptor.segmentType, "outer"))
        val first  = testDescriptor(outer, outer.getUniqueId.append(ZIOTestDescriptor.segmentType, "first"))
        val second = testDescriptor(outer, outer.getUniqueId.append(ZIOTestDescriptor.segmentType, "second"))
        val other  = testDescriptor(root, rootId.append(ZIOTestDescriptor.segmentType, "other"))
        val index  = ZIOTestClassRunner.indexByUniqueId(root)
        val all    = List(root, outer, first, second, other)
        assertTrue(
          index.size == all.size,
          all.forall(descriptor => index.get(descriptor.getUniqueId).exists(_ eq descriptor))
        )
      },
      test("keeps the descriptor that findByUniqueId finds when two have the same unique id") {
        val rootId                        = UniqueId.forEngine("zio").append(ZIOTestClassDescriptor.segmentType, "Spec")
        val duplicateId                   = rootId.append(ZIOSuiteTestDescriptor.segmentType, "duplicate")
        val root                          = rootDescriptor(rootId)
        val outer                         = suiteDescriptor(root, rootId.append(ZIOSuiteTestDescriptor.segmentType, "outer"))
        val deep                          = suiteDescriptor(outer, duplicateId)
        val shallow                       = suiteDescriptor(root, duplicateId)
        val found: Option[TestDescriptor] = root.findByUniqueId(duplicateId).toScala
        assertTrue(
          found.exists(_ eq deep),
          shallow ne deep,
          ZIOTestClassRunner.indexByUniqueId(root).get(duplicateId).exists(_ eq deep)
        )
      }
    )
  )
}
