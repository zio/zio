package zio.test

/**
 * The expected renderings of `FailureRenderingSpec` on Scala 2.12, with `§`
 * standing for the escape character.
 */
object FailureRenderingExpected {
  val renderings: Map[String, String] = Map(
    "labelled conjunction" ->
      """  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m2§[0m§[0m
  §[33m§[1mlbl§[0m§[0m
  §[1m§[36m§[34m1§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(2)§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:23 §[0m
  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m3§[0m§[0m
  §[33m§[1mlbl§[0m§[0m
  §[1m§[36m§[34m1§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(3)§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:23 §[0m""",
    "labelled disjunction" ->
      """  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m2§[0m§[0m
  §[33m§[1ma§[0m§[0m
  §[1m§[36m§[34m1§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(2)§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:24 §[0m
  §[31m✗ §[0m§[1m§[34m2§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m3§[0m§[0m
  §[33m§[1mb§[0m§[0m
  §[1m§[36m§[34m2§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(3)§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:24 §[0m""",
    "negation" ->
      """  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[35mwas equal to§[0m §[1m§[34m1§[0m§[0m
  §[33m§[1mneg§[0m§[0m
  §[1m§[36m§[34m1§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(1)§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:25 §[0m""",
    "labelled assertions" ->
      """  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m2§[0m§[0m
  §[33m§[1minner§[0m§[0m
  §[1m§[36m§[34mOption(1)§[0m did not satisfy §[36misSome(§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(2).label("inner")).label("outer")§[0m§[0m§[0m
  §[2misSome = §[0m1
  §[2mOption(1) = §[0mSome(1)
  §[36mat FailureRenderingSpec.scala:26 §[0m""",
    "combined assertions" ->
      """  §[31m✗ §[0m§[1m§[34mList§[0m§[0m §[31mdid not§[0m §[31mcontain§[0m §[1m§[34m4§[0m§[0m
  §[33m§[1mcombined§[0m§[0m
  §[1m§[36m§[34mList(1, 2, 3)§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mcontains§[0m§[0m§[1m§[36m(4) && hasSize(equalTo(2))§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:27 §[0m
  §[31m✗ §[0m§[1m§[34m3§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m2§[0m§[0m
  §[33m§[1mcombined§[0m§[0m
  §[1m§[36m§[34mList(1, 2, 3)§[0m did not satisfy §[36mcontains(4) && hasSize(§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(2))§[0m§[0m§[0m
  §[2mhasSize = §[0m3
  §[36mat FailureRenderingSpec.scala:27 §[0m""",
    "classic case class" ->
      """  §[31m✗ Person.name : expected 'Bob' got 'Alice'
Person.address.street : expected 'Oak Street' got 'Elm Street'
Person.tags[1] : expected 'c' got 'b'
§[0m
  §[1m§[36m§[34malice§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(bob)§[0m§[0m§[0m
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:28 §[0m""",
    "classic list" ->
      """  §[31m✗ $colon$colon[2] : expected '4' got '3'
§[0m
  §[1m§[36m§[34mList(1, 2, 3)§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(List(1, 2, 4))§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:29 §[0m""",
    "classic nested" ->
      """  §[31m✗ §[0m§[1m§[34mMap(§[0m§[0m
  §[31m  §[0m§[1m§[34m  "k" -> List(Person(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Alice",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m "Elm Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m    ),§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m List("a", "b")§[0m§[0m
  §[31m  §[0m§[1m§[34m  ))§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m §[31mwas not equal to§[0m §[1m§[34mMap(§[0m§[0m
  §[31m  §[0m§[1m§[34m  "k" -> List(Person(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Bob",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m "Oak Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m    ),§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m List("a", "c")§[0m§[0m
  §[31m  §[0m§[1m§[34m  ))§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m
  §[1m§[36m§[34mMap("k" -> List(alice))§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(Map("k" -> List(bob)))§[0m§[0m§[0m
  §[2mMap("k" -> List(alice)) = §[0mMap(
    "k" -> List(Person(
      §[2m =§[0m "Alice",
      §[2m =§[0m 42,
      §[2m =§[0m Address(
        §[2m =§[0m "Elm Street",
        §[2m =§[0m 13
      ),
      §[2m =§[0m List("a", "b")
    ))
  )
  §[36mat FailureRenderingSpec.scala:30 §[0m""",
    "classic primitive" ->
      """  §[31m✗ §[0m§[1m§[34m"abc"§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m"abd"§[0m§[0m
  §[1m§[36m§[34m"abc"§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m("abd")§[0m§[0m§[0m
  §[36mat FailureRenderingSpec.scala:31 §[0m""",
    "classic not equal" ->
      """  §[31m✗ §[0m§[35m§[0m
  §[1m§[36m§[34malice§[0m did not satisfy §[36mnot(§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(alice))§[0m§[0m§[0m
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:32 §[0m""",
    "smart case class" ->
      """  §[31m✗ §[0m§[1m§[34mPerson(§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m "Alice",§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Elm Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m  ),§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m List("a", "b")§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m §[31mwas not equal to§[0m §[1m§[34mPerson(§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m "Bob",§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Oak Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m  ),§[0m§[0m
  §[31m  §[0m§[1m§[34m  §[2m =§[0m List("a", "c")§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m
  §[1malice§[0m§[1m§[33m == bob§[0m§[0m§[1m§[0m
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:33 §[0m""",
    "smart field" ->
      """  §[31m✗ §[0m§[1m§[34m"Elm Street"§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m"Main Street"§[0m§[0m
  §[1malice.address.street§[0m§[1m§[33m == "Main Street"§[0m§[0m§[1m§[0m
  §[2m.street = §[0m"Elm Street"
  §[2m.address = §[0mAddress(
    §[2m =§[0m "Elm Street",
    §[2m =§[0m 13
  )
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:34 §[0m""",
    "smart list" ->
      """  §[31m✗ There was a difference§[0m
  §[31m  §[0m§[4mExpected§[0m
  §[31m  §[0mList(1, 2, 4)
  §[31m  §[0m§[4mDiff§[0m§[2m §[31m-expected §[32m+obtained§[0m
  §[31m  §[0m§[0mList(
  §[31m  §[0m  §[2m2 = §[0m§[31m4§[0m → §[32m3§[0m
  §[31m  §[0m)
  §[1mList(1, 2, 3)§[0m§[1m§[33m == List(1, 2, 4)§[0m§[0m§[1m§[0m
  §[2m(1, 2, 3) = §[0mList(1, 2, 3)
  §[2mList = §[0mscala.collection.immutable.List$@<hash>
  §[36mat FailureRenderingSpec.scala:35 §[0m""",
    "smart nested" ->
      """  §[31m✗ §[0m§[1m§[34mMap(§[0m§[0m
  §[31m  §[0m§[1m§[34m  "k" -> List(Person(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Alice",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m "Elm Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m    ),§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m List("a", "b")§[0m§[0m
  §[31m  §[0m§[1m§[34m  ))§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m §[31mwas not equal to§[0m §[1m§[34mMap(§[0m§[0m
  §[31m  §[0m§[1m§[34m  "k" -> List(Person(§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m "Bob",§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m 42,§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m Address(§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m "Oak Street",§[0m§[0m
  §[31m  §[0m§[1m§[34m      §[2m =§[0m 13§[0m§[0m
  §[31m  §[0m§[1m§[34m    ),§[0m§[0m
  §[31m  §[0m§[1m§[34m    §[2m =§[0m List("a", "c")§[0m§[0m
  §[31m  §[0m§[1m§[34m  ))§[0m§[0m
  §[31m  §[0m§[1m§[34m)§[0m§[0m
  §[1mMap("k" -> List(alice))§[0m§[1m§[33m == Map("k" -> List(bob))§[0m§[0m§[1m§[0m
  §[2m("k" -> List(alice)) = §[0mMap(
    "k" -> List(Person(
      §[2m =§[0m "Alice",
      §[2m =§[0m 42,
      §[2m =§[0m Address(
        §[2m =§[0m "Elm Street",
        §[2m =§[0m 13
      ),
      §[2m =§[0m List("a", "b")
    ))
  )
  §[2mMap = §[0mscala.collection.immutable.Map$@<hash>
  §[36mat FailureRenderingSpec.scala:36 §[0m""",
    "smart several" ->
      """  §[31m✗ §[0m§[1m§[34m42§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m41§[0m§[0m
  §[1malice.age§[0m§[1m§[33m == 41§[0m§[0m§[1m§[0m
  §[2m.age = §[0m42
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:37 §[0m
  §[31m✗ §[0m§[1m§[34mList§[0m§[0m §[31mdid not§[0m §[31mcontain§[0m §[1m§[34m"z"§[0m§[0m
  §[1malice.tags§[0m§[1m§[33m.contains("z")§[0m§[0m§[1m§[0m
  §[2m.tags = §[0mList("a", "b")
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:37 §[0m
  §[31m✗ §[0m§[1m§[34m"Bob"§[0m§[0m §[35mwas equal to§[0m §[1m§[34m"Bob"§[0m§[0m
  §[1mbob.name§[0m§[1m§[33m == "Bob"§[0m§[0m§[1m§[0m
  §[2m.name = §[0m"Bob"
  §[2mbob = §[0mPerson(
    §[2m =§[0m "Bob",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Oak Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "c")
  )
  §[36mat FailureRenderingSpec.scala:37 §[0m""",
    "smart labelled" ->
      """  §[31m✗ §[0m§[1m§[34m"Alice"§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m"Bob"§[0m§[0m
  §[33m§[1mnames§[0m§[0m
  §[1malice.name§[0m§[1m§[33m == "Bob"§[0m§[0m§[1m§[0m
  §[2m.name = §[0m"Alice"
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:38 §[0m""",
    "smart and classic" ->
      """  §[31m✗ §[0m§[1m§[34m42§[0m§[0m §[31mwas not§[0m §[31mgreater than§[0m §[1m§[34m50§[0m§[0m
  §[1malice.age§[0m§[1m§[33m > 50§[0m§[0m§[1m§[0m
  §[2m.age = §[0m42
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:39 §[0m
  §[31m✗ §[0m§[1m§[34m2§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m3§[0m§[0m
  §[1m§[36m§[34mbob.tags§[0m did not satisfy §[36mhasSize(§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(3))§[0m§[0m§[0m
  §[2mhasSize = §[0m2
  §[2mbob.tags = §[0mList("a", "c")
  §[36mat FailureRenderingSpec.scala:39 §[0m""",
    "smart option" ->
      """  §[31m✗ §[0m§[1m§[34mSome§[0m§[0m §[31mdid not§[0m §[31mcontain§[0m §[1m§[34m1§[0m§[0m
  §[1mOption(alice).map(_.age)§[0m§[1m§[33m.contains(1)§[0m§[0m§[1m§[0m
  §[2m.map(_.age) = §[0mSome(42)
  §[2m(alice) = §[0mSome(Person(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  ))
  §[2mOption = §[0mscala.Option$@<hash>
  §[36mat FailureRenderingSpec.scala:40 §[0m""",
    "smart comparison" ->
      """  §[31m✗ §[0m§[1m§[34m42§[0m§[0m §[31mwas not§[0m §[31mless than§[0m §[1m§[34m10§[0m§[0m
  §[1malice.age§[0m§[1m§[33m < 10§[0m§[0m§[1m§[0m
  §[2m.age = §[0m42
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:41 §[0m""",
    "property test" ->
      """  Test failed after 1 iteration with input: §[31m1§[0m
  Original input before shrinking was: §[31m9§[0m
  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not§[0m §[31mgreater than§[0m §[1m§[34m100§[0m§[0m
  §[1mn§[0m§[1m§[33m > 100§[0m§[0m§[1m§[0m
  §[2mn = §[0m1
  §[36mat FailureRenderingSpec.scala:42 §[0m""",
    "labelled property test" ->
      """  Test failed after 1 iteration with input: §[31m1§[0m
  Original input before shrinking was: §[31m9§[0m
  §[31m✗ §[0m§[1m§[34m1§[0m§[0m §[31mwas not§[0m §[31mgreater than§[0m §[1m§[34m100§[0m§[0m
  §[33m§[1mbig§[0m§[0m
  §[1mn§[0m§[1m§[33m > 100§[0m§[0m§[1m§[0m
  §[2mn = §[0m1
  §[36mat FailureRenderingSpec.scala:43 §[0m""",
    "passing and failing" ->
      """  §[31m✗ §[0m§[35m§[0m
  §[1m§[36m§[34malice§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(alice)§[0m§[0m§[0m
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:44 §[0m
  §[31m✗ §[0m§[1m§[34m42§[0m§[0m §[31mwas not equal to§[0m §[1m§[34m1§[0m§[0m
  §[1malice.age§[0m§[1m§[33m == 1§[0m§[0m§[1m§[0m
  §[2m.age = §[0m42
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:44 §[0m""",
    "negated and failing" ->
      """  §[31m✗ Person.name : expected 'Bob' got 'Alice'
Person.address.street : expected 'Oak Street' got 'Elm Street'
Person.tags[1] : expected 'c' got 'b'
§[0m
  §[1m§[36m§[34malice§[0m did not satisfy §[36m§[0m§[0m§[1m§[33mequalTo§[0m§[0m§[1m§[36m(bob)§[0m§[0m§[0m
  §[2malice = §[0mPerson(
    §[2m =§[0m "Alice",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Elm Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "b")
  )
  §[36mat FailureRenderingSpec.scala:45 §[0m
  §[31m✗ §[0m§[1m§[34mList§[0m§[0m §[31mwas not§[0m §[31mempty§[0m §[31m(size 2)§[0m
  §[1mbob.tags§[0m§[1m§[33m.isEmpty§[0m§[0m§[1m§[0m
  §[2m.tags = §[0mList("a", "c")
  §[2mbob = §[0mPerson(
    §[2m =§[0m "Bob",
    §[2m =§[0m 42,
    §[2m =§[0m Address(
      §[2m =§[0m "Oak Street",
      §[2m =§[0m 13
    ),
    §[2m =§[0m List("a", "c")
  )
  §[36mat FailureRenderingSpec.scala:45 §[0m"""
  )
}
