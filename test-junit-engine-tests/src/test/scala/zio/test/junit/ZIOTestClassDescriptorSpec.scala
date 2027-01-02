package zio.test.junit

import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.support.descriptor.EngineDescriptor
import zio.test._

object ZIOTestClassDescriptorSpec extends ZIOSpecDefault {

  def spec = suite("ZIOTestClassDescriptorSpec")(
    test("uses the companion object when it is a spec") {
      assertTrue(descriptor(classOf[ClassOfSpecObject]).spec eq ClassOfSpecObject)
    },
    test("creates an instance of the class when its companion object is not a spec") {
      val result = descriptor(classOf[SpecClassWithPlainCompanion])
      val tests  = result.getChildren.size
      assertTrue(result.spec.isInstanceOf[SpecClassWithPlainCompanion], tests == 1)
    }
  )

  private def descriptor(testClass: Class[_]): ZIOTestClassDescriptor = {
    val engineId = UniqueId.forEngine("zio")
    new ZIOTestClassDescriptor(
      new EngineDescriptor(engineId, "ZIO"),
      engineId.append(ZIOTestClassDescriptor.segmentType, testClass.getName),
      testClass
    )
  }
}

class ClassOfSpecObject
object ClassOfSpecObject extends ZIOSpecDefault {
  def spec = test("in the object")(assertCompletes)
}

class SpecClassWithPlainCompanion extends ZIOSpecDefault {
  def spec = test(SpecClassWithPlainCompanion.label)(assertCompletes)
}
object SpecClassWithPlainCompanion {
  val label = "in the class"
}
