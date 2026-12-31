package zio.test

object TestArrowSpec extends ZIOBaseSpec {

  import TestArrow._

  def createMeta(
    span: Option[Span] = None,
    parentSpan: Option[Span] = None,
    code: Option[String] = None,
    location: Option[String] = None,
    completeCode: Option[String] = None,
    customLabel: Option[String] = None,
    genFailureDetails: Option[GenFailureDetails] = None
  ) =
    new Meta(
      TestArrowF[Any, Nothing](_ => TestTrace.fail),
      span,
      parentSpan,
      code,
      location,
      completeCode,
      customLabel,
      genFailureDetails
    )

  private val leaf: TestTrace[Boolean]  = TestTrace.boolean(false)(ErrorMessage.text("leaf"))
  private val coded: TestTrace[Boolean] = leaf.withCompleteCode(Some("code"))

  private def parentOf(child: TestTrace[Boolean]): TestTrace[Boolean] =
    TestTrace.Node(Result.succeed(true), children = Some(child))

  def spec =
    suite("TestArrowSpec")(
      suite(".meta")(
        test("change None span") {
          val span = Some(Span(0, 1))
          val meta = createMeta(span = None)
          val res1 = meta.meta(span = None).asInstanceOf[Meta[Any, Nothing]].span
          val res2 = meta.meta(span = span).asInstanceOf[Meta[Any, Nothing]].span
          assertTrue(res1 == None && res2 == span)
        },
        test("change Some span") {
          val span1 = Some(Span(0, 1))
          val span2 = Some(Span(2, 3))
          val meta  = createMeta(span = span1)
          val res1  = meta.meta(span = None).asInstanceOf[Meta[Any, Nothing]].span
          val res2  = meta.meta(span = span2).asInstanceOf[Meta[Any, Nothing]].span
          assertTrue(res1 == span1 && res2 == span2)
        },
        test("change None parentSpan") {
          val parentSpan = Some(Span(0, 1))
          val meta       = createMeta(parentSpan = None)
          val res1       = meta.meta(parentSpan = None).asInstanceOf[Meta[Any, Nothing]].parentSpan
          val res2       = meta.meta(parentSpan = parentSpan).asInstanceOf[Meta[Any, Nothing]].parentSpan
          assertTrue(res1 == None && res2 == parentSpan)
        },
        test("change Some parentSpan") {
          val parentSpan1 = Some(Span(0, 1))
          val parentSpan2 = Some(Span(2, 3))
          val meta        = createMeta(parentSpan = parentSpan1)
          val res1        = meta.meta(parentSpan = None).asInstanceOf[Meta[Any, Nothing]].parentSpan
          val res2        = meta.meta(parentSpan = parentSpan2).asInstanceOf[Meta[Any, Nothing]].parentSpan
          assertTrue(res1 == parentSpan1 && res2 == parentSpan2)
        },
        test("change None code") {
          val code = Some("some code")
          val meta = createMeta(code = None)
          val res1 = meta.meta(code = None).asInstanceOf[Meta[Any, Nothing]].code
          val res2 = meta.meta(code = code).asInstanceOf[Meta[Any, Nothing]].code
          assertTrue(res1 == None && res2 == code)
        },
        test("change Some code") {
          val code1 = Some("some code")
          val code2 = Some("other code")
          val meta  = createMeta(code = code1)
          val res1  = meta.meta(code = None).asInstanceOf[Meta[Any, Nothing]].code
          val res2  = meta.meta(code = code2).asInstanceOf[Meta[Any, Nothing]].code
          assertTrue(res1 == code1 && res2 == code2)
        },
        test("change None location") {
          val location = Some("some location")
          val meta     = createMeta(location = None)
          val res1     = meta.meta(location = None).asInstanceOf[Meta[Any, Nothing]].location
          val res2     = meta.meta(location = location).asInstanceOf[Meta[Any, Nothing]].location
          assertTrue(res1 == None && res2 == location)
        },
        test("change Some location") {
          val location1 = Some("some location")
          val location2 = Some("other location")
          val meta      = createMeta(location = location1)
          val res1      = meta.meta(location = None).asInstanceOf[Meta[Any, Nothing]].location
          val res2      = meta.meta(location = location2).asInstanceOf[Meta[Any, Nothing]].location
          assertTrue(res1 == location1 && res2 == location2)
        },
        test("change None completeCode") {
          val completeCode = Some("some completeCode")
          val meta         = createMeta(completeCode = None)
          val res1         = meta.meta(completeCode = None).asInstanceOf[Meta[Any, Nothing]].completeCode
          val res2         = meta.meta(completeCode = completeCode).asInstanceOf[Meta[Any, Nothing]].completeCode
          assertTrue(res1 == None && res2 == completeCode)
        },
        test("change Some completeCode") {
          val completeCode1 = Some("some completeCode")
          val completeCode2 = Some("other completeCode")
          val meta          = createMeta(completeCode = completeCode1)
          val res1          = meta.meta(completeCode = None).asInstanceOf[Meta[Any, Nothing]].completeCode
          val res2          = meta.meta(completeCode = completeCode2).asInstanceOf[Meta[Any, Nothing]].completeCode
          assertTrue(res1 == completeCode1 && res2 == completeCode2)
        },
        test("change None customLabel") {
          val customLabel = Some("some customLabel")
          val meta        = createMeta(customLabel = None)
          val res1        = meta.meta(customLabel = None).asInstanceOf[Meta[Any, Nothing]].customLabel
          val res2        = meta.meta(customLabel = customLabel).asInstanceOf[Meta[Any, Nothing]].customLabel
          assertTrue(res1 == None && res2 == customLabel)
        },
        test("change Some customLabel") {
          val customLabel1 = Some("some customLabel")
          val customLabel2 = Some("other customLabel")
          val meta         = createMeta(customLabel = customLabel1)
          val res1         = meta.meta(customLabel = None).asInstanceOf[Meta[Any, Nothing]].customLabel
          val res2         = meta.meta(customLabel = customLabel2).asInstanceOf[Meta[Any, Nothing]].customLabel
          assertTrue(res1 == customLabel1 && res2 == customLabel2)
        },
        test("change None genFailureDetails") {
          val genFailureDetails = Some(GenFailureDetails(None, None, 1))
          val meta              = createMeta(genFailureDetails = None)
          val res1              = meta.meta(genFailureDetails = None).asInstanceOf[Meta[Any, Nothing]].genFailureDetails
          val res2              = meta.meta(genFailureDetails = genFailureDetails).asInstanceOf[Meta[Any, Nothing]].genFailureDetails
          assertTrue(res1 == None && res2.map(_.iterations == 1).getOrElse(false))
        },
        test("change Some genFailureDetails") {
          val genFailureDetails1 = Some(GenFailureDetails(None, None, 1))
          val genFailureDetails2 = Some(GenFailureDetails(None, None, 2))
          val meta               = createMeta(genFailureDetails = genFailureDetails1)
          val res1               = meta.meta(genFailureDetails = None).asInstanceOf[Meta[Any, Nothing]].genFailureDetails
          val res2 =
            meta.meta(genFailureDetails = genFailureDetails2).asInstanceOf[Meta[Any, Nothing]].genFailureDetails
          assertTrue(res1.map(_.iterations == 1).getOrElse(false) && res2.map(_.iterations == 2).getOrElse(false))
        }
      ),
      suite("Span substring bounds")(
        test("correctly handles valid span bounds within string length") {
          val span = Span(0, 3)
          assertTrue(span.substring("foo bar baz") == "foo")
        },
        test("clamps start when it is out of bounds") {
          val span = Span(-3, 3)
          assertTrue(span.substring("foo bar baz") == "foo")
        },
        test("clamps end when it exceeds string length") {
          val span = Span(0, 10)
          assertTrue(span.substring("foo") == "foo")
        },
        test("clamps both start and end when both are out of bounds") {
          val span = Span(-5, 10)
          assertTrue(span.substring("baz") == "baz")
        },
        test("returns empty string when start equals end") {
          val span = Span(3, 3)
          assertTrue(span.substring("foo bar baz") == "")
        },
        test("returns empty string when start is greater than end") {
          val span = Span(4, 2)
          assertTrue(span.substring("foo bar baz") == "")
        }
      ),
      test("stack safety - bug #10051") {
        val depth = 20000
        val step  = TestArrow.fromFunction[Int, Int](_ + 1)
        val arrow = (0 until depth).foldLeft(TestArrow.succeed(0): TestArrow[Any, Int]) { (acc, _) =>
          acc >>> step
        }
        val testTrace = TestArrow.run(arrow, Right(()))
        assertTrue(testTrace.result == Result.Succeed(depth))
      } @@ TestAspect.jvmOnly,
      suite("run resumes with die")(
        test("suspend") {
          val ex      = new Exception("test")
          val failing = TestArrow.suspend[Any, Int](_ => throw ex)
          val arrow = failing >>> TestArrow.makeEither(
            onFail = TestTrace.die,
            onSucceed = _ => TestTrace.fail("expected failure")
          )

          val testTrace = TestArrow.run(arrow, Right(()))
          assertTrue(testTrace.result == Result.Die(ex))
        },
        test("succeed") {
          val ex      = new Exception("test")
          val failing = TestArrow.succeed[Int](throw ex)
          val arrow = failing >>> TestArrow.makeEither(
            onFail = TestTrace.die,
            onSucceed = _ => TestTrace.fail("expected failure")
          )

          val testTrace = TestArrow.run(arrow, Right(()))
          assertTrue(testTrace.result == Result.Die(ex))
        }
      ),
      suite("TestTrace")(
        test("withCompleteCode(None) returns a leaf itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withCompleteCode(None) returns `&&` itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf && leaf
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withCompleteCode(None) returns `||` itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf || leaf
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withCompleteCode(None) returns `!` itself when nothing is set") {
          val trace: TestTrace[Boolean] = !leaf
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withCompleteCode(None) returns `>>>` itself when nothing is set") {
          val trace: TestTrace[Boolean] = TestTrace.succeed(1) >>> leaf
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withCompleteCode(None) returns a node with a child itself when nothing is set") {
          val trace: TestTrace[Boolean] = parentOf(leaf)
          assertTrue(trace.withCompleteCode(None) eq trace)
        },
        test("withGenFailureDetails(None) returns a leaf itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withGenFailureDetails(None) returns `&&` itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf && leaf
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withGenFailureDetails(None) returns `||` itself when nothing is set") {
          val trace: TestTrace[Boolean] = leaf || leaf
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withGenFailureDetails(None) returns `!` itself when nothing is set") {
          val trace: TestTrace[Boolean] = !leaf
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withGenFailureDetails(None) returns `>>>` itself when nothing is set") {
          val trace: TestTrace[Boolean] = TestTrace.succeed(1) >>> leaf
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withGenFailureDetails(None) returns a node with a child itself when nothing is set") {
          val trace: TestTrace[Boolean] = parentOf(leaf)
          assertTrue(trace.withGenFailureDetails(None) eq trace)
        },
        test("withCompleteCode(None) clears the code of a leaf") {
          val trace: TestTrace[Boolean] = coded
          assertTrue(trace.withCompleteCode(None) == leaf)
        },
        test("withCompleteCode(None) clears the code on the left of `&&`") {
          val trace: TestTrace[Boolean] = coded && leaf
          assertTrue(trace.withCompleteCode(None) == (leaf && leaf))
        },
        test("withCompleteCode(None) clears the code on the right of `&&`") {
          val trace: TestTrace[Boolean] = leaf && coded
          assertTrue(trace.withCompleteCode(None) == (leaf && leaf))
        },
        test("withCompleteCode(None) clears the code on the left of `||`") {
          val trace: TestTrace[Boolean] = coded || leaf
          assertTrue(trace.withCompleteCode(None) == (leaf || leaf))
        },
        test("withCompleteCode(None) clears the code on the right of `||`") {
          val trace: TestTrace[Boolean] = leaf || coded
          assertTrue(trace.withCompleteCode(None) == (leaf || leaf))
        },
        test("withCompleteCode(None) clears the code under `!`") {
          val trace: TestTrace[Boolean] = !coded
          assertTrue(trace.withCompleteCode(None) == !leaf)
        },
        test("withCompleteCode(None) clears the code on the left of `>>>`") {
          val trace: TestTrace[Boolean] = coded >>> leaf
          assertTrue(trace.withCompleteCode(None) == (leaf >>> leaf))
        },
        test("withCompleteCode(None) clears the code on the right of `>>>`") {
          val trace: TestTrace[Boolean] = leaf >>> coded
          assertTrue(trace.withCompleteCode(None) == (leaf >>> leaf))
        },
        test("withCompleteCode(None) clears the code of a child") {
          val trace: TestTrace[Boolean] = parentOf(coded)
          assertTrue(trace.withCompleteCode(None) == parentOf(leaf))
        },
        test("withGenFailureDetails sets the details of a node") {
          val details = GenFailureDetails(1, 1, 1L)
          val trace   = leaf.withGenFailureDetails(Some(details))
          assertTrue(trace.getGenFailureDetails == Some(details))
        },
        test("withGenFailureDetails sets the details of a child") {
          val details = GenFailureDetails(1, 1, 1L)
          val trace   = parentOf(leaf).withGenFailureDetails(Some(details)).asInstanceOf[TestTrace.Node[Boolean]]
          assertTrue(trace.children.flatMap(_.getGenFailureDetails) == Some(details))
        }
      )
    )

}
