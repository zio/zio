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

package zio.test

import zio._
import zio.internal.stacktracer.SourceLocation
import zio.test.diff.Diff
import zio.test.internal.{OptionalImplicit, SmartAssertions}

import scala.quoted._
import scala.reflect.ClassTag

object SmartAssertMacros {
  def smartAssertSingle(expr: Expr[Boolean])(using Quotes): Expr[TestResult] =
    SmartAssertMacros.smartAssertSingle_impl(expr)

  def smartAssert(exprs: Expr[Seq[Boolean]])(using Quotes): Expr[TestResult] =
    SmartAssertMacros.smartAssert_impl(exprs)

  extension (using Quotes)(typeRepr: quotes.reflect.TypeRepr) {
    def typeTree: quotes.reflect.TypeTree = {
      import quotes.reflect._
      typeRepr.widen.asType match {
        case '[tp] => TypeTree.of[tp]
      }
    }
  }

  object MethodCall {
    def unapply(using Quotes)(
      tree: quotes.reflect.Term
    ): Option[(quotes.reflect.Term, String, List[quotes.reflect.TypeRepr], Option[List[quotes.reflect.Term]])] = {
      import quotes.reflect._
      tree match {
        case Select(lhs, name)                  => Some((lhs, name, List.empty, None))
        case TypeApply(Select(lhs, name), tpes) => Some((lhs, name, tpes.map(_.tpe), None))
        case Apply(select @ Select(lhs, name), args) if !select.symbol.isClassConstructor =>
          Some((lhs, name, List.empty, Some(args)))
        case Apply(TypeApply(select @ Select(lhs, name), tpes), args) if !select.symbol.isClassConstructor =>
          Some((lhs, name, tpes.map(_.tpe), Some(args)))
        case _ => None
      }
    }
  }

  /**
   * Matches an implicit conversion that the compiler has inserted, and returns
   * the term it converts and a function that converts another term. The
   * conversion and the term have the same position, and a conversion that is
   * written in the source code doesn't.
   */
  object InsertedConversion {
    def unapply(using Quotes)(
      tree: quotes.reflect.Term
    ): Option[(quotes.reflect.Term, quotes.reflect.Term => quotes.reflect.Term)] = {
      import quotes.reflect._
      // `flags.is(...)` would call the `is` of zio-test.
      def isConversion(convert: Term): Boolean =
        quotes.reflect.FlagsMethods.is(convert.symbol.flags)(Flags.Implicit) || (convert match {
          case Select(conversion, "apply") => conversion.tpe <:< TypeRepr.of[Conversion[Nothing, Any]]
          case _                           => false
        })
      // `false` for a by-name parameter, and for a parameter that needs a singleton type.
      def acceptsValue(convert: Term, original: Term): Boolean =
        convert.tpe.widen match {
          case MethodType(_, List(ByNameType(_)), _) => false
          case MethodType(_, List(param), _) =>
            original.tpe.widen <:< param && (original.tpe.widen.asType match {
              // not the same type when it depends on the value, as in `def ops(a: A): Ops[a.type]`
              case '[o] =>
                Apply(convert, List('{ ??? : o }.asTerm)).tpe.widen =:= Apply(convert, List(original)).tpe.widen
            })
          case _ => false
        }
      tree match {
        case Apply(convert, List(original))
            if original.pos.start == tree.pos.start && original.pos.end == tree.pos.end &&
              isConversion(convert) && acceptsValue(convert, original) =>
          Some((original, value => Apply(convert, List(value))))
        case Apply(InsertedConversion(original, convert), implicits) =>
          Some((original, value => Apply(convert(value), implicits)))
        case _ => None
      }
    }
  }

  // Overloads like `SizeCompareOps.==(Int)` behind `sizeIs` aren't universal equality, keep them as method calls.
  def isBuiltinEquals(using Quotes)(tree: quotes.reflect.Term): Boolean = {
    import quotes.reflect._
    def ownerIsBuiltin(select: Select): Boolean = {
      val owner = select.symbol.owner
      owner == defn.AnyClass || owner == defn.ObjectClass || defn.ScalaPrimitiveValueClasses.contains(owner)
    }
    tree match {
      case Apply(select: Select, _)               => ownerIsBuiltin(select)
      case Apply(TypeApply(select: Select, _), _) => ownerIsBuiltin(select)
      case _                                      => true
    }
  }

  case class PositionContext(start: Int)

  object PositionContext {
    def apply(using Quotes)(term: quotes.reflect.Term) = new PositionContext(term.pos.start)
  }

  def unsupportedOperationErrorExpr(using Quotes) = '{
    scala.compiletime.error(
      "Unsupported operation in 'assertTrue'\nPlease open an issue: https://github.com/zio/zio/issues/new"
    )
  }

  def transformAs[Start: Type, End: Type](
    expr: Expr[TestLens[End]]
  )(start: Expr[TestArrow[Any, Start]])(using PositionContext, Quotes): Expr[TestArrow[Any, End]] = {
    val res = expr match {
      case '{ TestLensAnyOps($lhs: TestLens[a]).anything } =>
        val arrow = transformAs[Start, a](lhs.asInstanceOf[Expr[TestLens[a]]])(start)
        '{ $arrow >>> SmartAssertions.anything }

      case '{ type a; TestLensAnyOps($lhs: TestLens[`a`]).custom($customAssertion: CustomAssertion[`a`, End]) } =>
        val arrow = transformAs[Start, a](lhs.asInstanceOf[Expr[TestLens[a]]])(start)
        '{ $arrow >>> SmartAssertions.custom[a, End]($customAssertion) }

      case '{ type a >: End; TestLensAnyOps($lhs: TestLens[`a`]).subtype[End] } =>
        val arrow = transformAs[Start, a](lhs.asInstanceOf[Expr[TestLens[a]]])(start)
        Expr.summon[ClassTag[End]] match {
          case Some(tag) =>
            '{ $arrow >>> SmartAssertions.as[a, End]($tag) }
          case None =>
            throw new Error("NEED CLASS TAG")
        }

      case '{ TestLensOptionOps($lhs: TestLens[Option[End]]).some } =>
        val arrow = transformAs[Start, Option[End]](lhs.asInstanceOf[Expr[TestLens[Option[End]]]])(start)
        '{ $arrow >>> SmartAssertions.isSome }

      case '{ type e; TestLensEitherOps[`e`, End]($lhs: TestLens[Either[`e`, End]]).right } =>
        val arrow = transformAs[Start, Either[e, End]](lhs.asInstanceOf[Expr[TestLens[Either[e, End]]]])(start)
        '{ $arrow >>> SmartAssertions.asRight }

      case '{ type e; TestLensEitherOps[End, `e`]($lhs: TestLens[Either[End, `e`]]).left } =>
        val arrow = transformAs[Start, Either[End, e]](lhs.asInstanceOf[Expr[TestLens[Either[End, e]]]])(start)
        '{ $arrow >>> SmartAssertions.asLeft }

      case '{ TestLensCauseOps($lhs: TestLens[Cause[End]]).failure } =>
        val arrow = transformAs[Start, Cause[End]](lhs.asInstanceOf[Expr[TestLens[Cause[End]]]])(start)
        '{ $arrow >>> SmartAssertions.asCauseFailure }

      case '{ type a; TestLensCauseOps($lhs: TestLens[Cause[`a`]]).die } =>
        val arrow = transformAs[Start, Cause[a]](lhs.asInstanceOf[Expr[TestLens[Cause[a]]]])(start)
        '{ $arrow >>> SmartAssertions.asCauseDie }

      case '{ type a; TestLensCauseOps($lhs: TestLens[Cause[`a`]]).interrupted } =>
        val arrow = transformAs[Start, Cause[a]](lhs.asInstanceOf[Expr[TestLens[Cause[a]]]])(start)
        '{ $arrow >>> SmartAssertions.asCauseInterrupted }

      case '{ type a; TestLensTryOps($lhs: TestLens[scala.util.Try[`a`]]).success } =>
        val arrow = transformAs[Start, scala.util.Try[a]](lhs.asInstanceOf[Expr[TestLens[scala.util.Try[a]]]])(start)
        '{ $arrow >>> SmartAssertions.asTrySuccess }

      case '{ type a; TestLensTryOps($lhs: TestLens[scala.util.Try[`a`]]).failure } =>
        val arrow = transformAs[Start, scala.util.Try[a]](lhs.asInstanceOf[Expr[TestLens[scala.util.Try[a]]]])(start)
        '{ $arrow >>> SmartAssertions.asTryFailure }

      case '{ type a; TestLensExitOps($lhs: TestLens[Exit[End, `a`]]).failure } =>
        val arrow = transformAs[Start, Exit[End, a]](lhs.asInstanceOf[Expr[TestLens[Exit[End, a]]]])(start)
        '{ $arrow >>> SmartAssertions.asExitFailure }

      case '{ type a; TestLensExitOps($lhs: TestLens[Exit[`a`, End]]).success } =>
        val arrow = transformAs[Start, Exit[a, End]](lhs.asInstanceOf[Expr[TestLens[Exit[a, End]]]])(start)
        '{ $arrow >>> SmartAssertions.asExitSuccess }

      case '{ type e; type a; TestLensExitOps($lhs: TestLens[Exit[`e`, `a`]]).die } =>
        val arrow = transformAs[Start, Exit[e, a]](lhs.asInstanceOf[Expr[TestLens[Exit[e, a]]]])(start)
        '{ $arrow >>> SmartAssertions.asExitDie }

      case '{ type e; type a; TestLensExitOps($lhs: TestLens[Exit[`e`, `a`]]).interrupted } =>
        val arrow = transformAs[Start, Exit[e, a]](lhs.asInstanceOf[Expr[TestLens[Exit[e, a]]]])(start)
        '{ $arrow >>> SmartAssertions.asExitInterrupted }

      case '{ type e; type a; TestLensExitOps($lhs: TestLens[Exit[`e`, `a`]]).cause } =>
        val arrow = transformAs[Start, Exit[e, a]](lhs.asInstanceOf[Expr[TestLens[Exit[e, a]]]])(start)
        '{ $arrow >>> SmartAssertions.asExitCause }

      case other =>
        start
    }
    res.asInstanceOf[Expr[TestArrow[Any, End]]]
  }

  def transform[A: Type](expr: Expr[A])(using PositionContext, Quotes): Expr[TestArrow[Any, A]] = {
    import quotes.reflect._
    def isBool(term: quotes.reflect.Term): Boolean =
      term.tpe.widen.asType match {
        case '[Boolean] => true
        case _          => false
      }

    def getSpan(term: quotes.reflect.Term): Expr[(Int, Int)] =
      Expr((term.pos.start - summon[PositionContext].start, term.pos.end - summon[PositionContext].start))

    def tpesPriority(tpe: TypeRepr): Int =
      tpe.toString match {
        case "Byte"   => 0
        case "Short"  => 1
        case "Char"   => 2
        case "Int"    => 3
        case "Long"   => 4
        case "Float"  => 5
        case "Double" => 6
        case _        => -1
      }

    // `true` for conversion from `lhs` to `rhs`.
    def implicitConversionDirection(lhs: TypeRepr, rhs: TypeRepr): Option[Boolean] =
      if (tpesPriority(lhs) == -1 || tpesPriority(rhs) == -1) {
        (lhs.asType, rhs.asType) match {
          case ('[l], '[r]) =>
            Expr.summon[l => r] match {
              case None => {
                Expr.summon[r => l] match {
                  case None => None
                  case _    => Some(false)
                }
              }
              case _ => Some(true)
            }
        }
      } else if (tpesPriority(lhs) - tpesPriority(rhs) > 0) Some(true)
      else Some(false)

    // Overloads like `SizeCompareOps.>(Int)` behind `sizeIs` have no `Ordering`, keep them as method calls.
    def canRewriteComparison(lhs: quotes.reflect.Term, rhs: quotes.reflect.Term): Boolean =
      (lhs.tpe.widen.asType, rhs.tpe.widen.asType) match {
        case ('[l], '[r]) =>
          implicitConversionDirection(lhs.tpe.widen, rhs.tpe.widen) match {
            case Some(true)  => Expr.summon[Ordering[r]].isDefined && Expr.summon[l => r].isDefined
            case Some(false) => Expr.summon[Ordering[l]].isEmpty || Expr.summon[r => l].isDefined
            case None        => Expr.summon[Ordering[l]].isDefined
          }
      }

    expr match {
      case '{ type t; type v; SmartAssertionOps[`t`](${ something }: `t`).is[`v`](${ Unseal(Lambda(terms, body)) }) } =>
        val lhs = transform(something).asInstanceOf[Expr[TestArrow[Any, t]]]
        val res = transformAs(body.asExprOf[TestLens[v]])(lhs)
        res.asInstanceOf[Expr[TestArrow[Any, A]]]

      case Unseal(tree @ Inlined(a, b, expr)) =>
        // https://github.com/zio/zio/issues/8571
        // always make sure to set the span on an Inlined tree back to its pre-inlining position since
        // the implicit PositionContext gets its 'start' argument from the pre-inlinining position.
        val preMacroExpansionSpan = getSpan(tree)
        val arrow                 = Inlined(a, b, transform(expr.asExprOf[A]).asTerm).asExprOf[zio.test.TestArrow[Any, A]]
        '{ $arrow.span($preMacroExpansionSpan) }

      case Unseal(tree @ Apply(Select(lhs, op @ (">" | ">=" | "<" | "<=")), List(rhs)))
          if canRewriteComparison(lhs, rhs) =>
        val span = getSpan(rhs)
        implicitConversionDirection(lhs.tpe.widen, rhs.tpe.widen) match {
          case Some(true) =>
            (lhs.tpe.widen.asType, rhs.tpe.widen.asType) match {
              case ('[l], '[r]) =>
                (Expr.summon[Ordering[r]], Expr.summon[l => r]) match {
                  case (Some(ord), Some(conv)) =>
                    op match {
                      case ">" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThanL(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case ">=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThanOrEqualToL(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThanL(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThanOrEqualToL(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                    }
                  case _ => unsupportedOperationErrorExpr
                }
            }
          case Some(false) =>
            (lhs.tpe.widen.asType, rhs.tpe.widen.asType) match {
              case ('[l], '[r]) =>
                (Expr.summon[Ordering[l]], Expr.summon[r => l]) match {
                  case (Some(ord), Some(conv)) =>
                    op match {
                      case ">" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThanR(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case ">=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThanOrEqualToR(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThanR(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThanOrEqualToR(${ rhs.asExprOf[r] })($ord, $conv)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                    }
                  case (None, _) =>
                    val span = getSpan(tree)
                    '{ TestArrow.succeed($expr).span($span) }
                  case _ => unsupportedOperationErrorExpr
                }
            }
          case None =>
            lhs.tpe.widen.asType match {
              case '[l] =>
                Expr.summon[Ordering[l]] match {
                  case Some(ord) =>
                    op match {
                      case ">" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThan(${ rhs.asExprOf[l] })($ord)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case ">=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .greaterThanOrEqualTo(${ rhs.asExprOf[l] })($ord)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThan(${ rhs.asExprOf[l] })($ord)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                      case "<=" =>
                        '{
                          ${ transform(lhs.asExprOf[l]) } >>> SmartAssertions
                            .lessThanOrEqualTo(${ rhs.asExprOf[l] })($ord)
                            .span($span)
                        }.asExprOf[TestArrow[Any, A]]
                    }
                  case _ => unsupportedOperationErrorExpr
                }
            }
        }

      case Unseal(tree @ MethodCall(lhs, "==", tpes, Some(List(rhs)))) if isBuiltinEquals(tree) =>
        val span = getSpan(rhs)
        (lhs.tpe.widen.asType, rhs.tpe.widen.asType) match {
          case ('[l], '[r]) =>
            Expr.summon[OptionalImplicit[Diff[l | r]]] match {
              case Some(optDiff) =>
                '{
                  ${ transform(lhs.asExpr) } >>> SmartAssertions
                    .equalTo(${ rhs.asExpr })($optDiff.asInstanceOf[OptionalImplicit[Diff[Any]]])
                    .span($span)
                }.asExprOf[TestArrow[Any, A]]
              case _ => throw new Error("OptionalImplicit should be always available")
            }
        }

      case Unseal(MethodCall(lhs, "&&", tpes, Some(List(rhs)))) if isBool(lhs) =>
        val span = getSpan(rhs)
        lhs.tpe.widen.asType match {
          case '[l] =>
            '{ ${ transform(lhs.asExprOf[Boolean]) } && { ${ transform(rhs.asExprOf[Boolean]) } } }
              .asExprOf[TestArrow[Any, A]]
        }

      case Unseal(MethodCall(lhs, "||", tpes, Some(List(rhs)))) if isBool(lhs) =>
        val span = getSpan(rhs)
        lhs.tpe.widen.asType match {
          case '[l] =>
            '{ ${ transform(lhs.asExprOf[Boolean]) } || { ${ transform(rhs.asExprOf[Boolean]) } } }
              .asExprOf[TestArrow[Any, A]]
        }

      case Unseal(method @ MethodCall(lhs, name, tpeArgs, args)) =>
        def body(param: Term): Term =
          (tpeArgs, args) match {
            case (Nil, None) =>
              try Select.unique(param, name)
              catch {
                case _: AssertionError =>
                  def getFieldOrMethod(tpe: TypeRepr, owner: Tree): Select = {
                    val s = tpe.typeSymbol
                    val member = s.fieldMembers
                      .find(f => f.name == name)
                      .orElse(s.methodMember(name).filter(_.declarations.nonEmpty).headOption)
                      .getOrElse(
                        report.errorAndAbort(s"Could not resolve $name on ${owner.show(using Printer.TreeStructure)}")
                      )
                    Select(param, member)
                  }

                  lhs.underlyingArgument match {
                    case Block(List(cls: ClassDef), term) =>
                      // if this is new instance of anonymous class - take symbol from it instead of block
                      getFieldOrMethod(term.tpe, term)

                    case Typed(Block(List(cls: ClassDef), term), _) =>
                      getFieldOrMethod(term.tpe, term)

                    // Tries to find directly the referenced method on lhs's type (or if lhs is method, on lhs's returned type)
                    case lhs =>
                      if lhs.symbol == Symbol.noSymbol then
                        report.errorAndAbort(s"Can't get symbol of ${lhs.show(using Printer.TreeStructure)}")
                      else
                        lhs.symbol.tree match {
                          case DefDef(_, _, tpt, _) =>
                            getFieldOrMethod(tpt.tpe, tpt)
                          case _ =>
                            getFieldOrMethod(lhs.tpe, lhs)
                        }
                  }
              }
            case (tpeArgs, Some(args)) => Select.overloaded(param, name, tpeArgs, args)
            case (tpeArgs, None)       => TypeApply(Select.unique(param, name), tpeArgs.map(_.typeTree))
          }

        val tpe = lhs.tpe.widen

        val isStaticJavaQualifier =
          lhs.symbol != Symbol.noSymbol && {
            val flagsShow = lhs.symbol.flags.show
            flagsShow.contains("Flags.JavaDefined") && flagsShow.contains("Flags.Module")
          }

        // `false` when the type of the result depends on `lhs`, as in `outer.inner: outer.Inner`
        def keepsType: Boolean =
          tpe.asType match {
            case '[l] => body('{ ??? : l }.asTerm).tpe <:< TypeRepr.of[A]
          }

        if (tpe.typeSymbol.isPackageDef || isStaticJavaQualifier || !keepsType)
          '{ TestArrow.succeed($expr).span(${ getSpan(method) }) }
        else
          lhs match {
            // `s.nonEmpty` is `augmentString(s).nonEmpty`. The source code doesn't
            // show the conversion, so neither does the rendered assertion.
            case InsertedConversion(original, convert) =>
              original.tpe.widen.asType match {
                case '[o] =>
                  val selectBody = '{ (from: o) =>
                    ${ body(convert('{ from }.asTerm)).asExprOf[A] }
                  }
                  val originalExpr = transform(original.asExprOf[o]).asExprOf[TestArrow[Any, o]]
                  val assertExpr   = '{ TestArrow.fromFunction[o, A](${ selectBody }) }
                  val pos          = summon[PositionContext]
                  val span         = Expr((lhs.pos.end - pos.start, method.pos.end - pos.start))
                  '{ $originalExpr >>> $assertExpr.span($span) }
              }
            case _ =>
              tpe.asType match {
                case '[l] =>
                  val selectBody = '{ (from: l) =>
                    ${ body('{ from }.asTerm).asExprOf[A] }
                  }
                  val lhsExpr    = transform(lhs.asExprOf[l]).asExprOf[TestArrow[Any, l]]
                  val assertExpr = '{ TestArrow.fromFunction[l, A](${ selectBody }) }
                  val pos        = summon[PositionContext]
                  val span       = Expr((lhs.pos.end - pos.start, method.pos.end - pos.start))
                  '{ $lhsExpr >>> $assertExpr.span($span) }
              }
          }

      case Unseal(tree) =>
        val span = getSpan(tree)
        '{ TestArrow.succeed($expr).span($span) }
    }
  }

  def smartAssertSingle_impl(using Quotes)(value: Expr[Boolean]): Expr[TestResult] = {
    import quotes.reflect._
    val (stats, expr) = value.asTerm match {
      case Block(stats, tree) => (stats, tree.asExprOf[Boolean])
      case _                  => (Nil, value)
    }

    given PositionContext = PositionContext(expr.asTerm)
    val code              = Expr(Macros.showExpr(expr))
    val arrow             = transform(expr).asExprOf[TestArrow[Any, Boolean]]
    val pos               = expr.asTerm.pos
    val location          = Expr(Some(s"${pos.sourceFile.path}:${pos.endLine + 1}"))
    val result            = '{ TestResult.cached($arrow.withCode($code).meta(location = $location)) }
    if stats.isEmpty then result else Block(stats, result.asTerm).asExprOf[TestResult]
  }

  def smartAssert_impl(using Quotes)(values: Expr[Seq[Boolean]]): Expr[TestResult] = {
    import quotes.reflect._

    values match {
      case Varargs(head +: tail) =>
        tail.foldLeft(smartAssertSingle_impl(head)) { (acc, expr) =>
          '{ $acc && ${ smartAssertSingle_impl(expr) } }
        }

      case other =>
        throw new Error(s"Improper Varargs: ${other}")
    }
  }

  object Unseal {
    def unapply(using Quotes)(expr: Expr[_]): Option[quotes.reflect.Term] = {
      import quotes.reflect._
      Some(expr.asTerm)
    }
  }
}

object Macros {
  def assertZIO_impl[R: Type, E: Type, A: Type](
    effect: Expr[ZIO[R, E, A]]
  )(assertion: Expr[Assertion[A]])(using Quotes): Expr[ZIO[R, E, TestResult]] = {
    import quotes.reflect._
    val code          = Expr(showExpr(effect))
    val assertionCode = Expr(showExpr(assertion))
    '{ _root_.zio.test.CompileVariants.assertZIOProxy($effect, $code, $assertionCode)($assertion) }
  }

  def assert_impl[A](
    value: Expr[A]
  )(assertion: Expr[Assertion[A]], trace: Expr[Trace], sourceLocation: Expr[SourceLocation])(using
    Quotes,
    Type[A]
  ): Expr[TestResult] = {
    import quotes.reflect._
    val code          = showExpr(value)
    val assertionCode = showExpr(assertion)
    '{
      _root_.zio.test.CompileVariants
        .assertProxy($value, ${ Expr(code) }, ${ Expr(assertionCode) })($assertion)($trace, $sourceLocation)
    }
  }

  def showExpr[A](expr: Expr[A])(using Quotes): String = {
    import quotes.reflect._
    expr.asTerm.pos.sourceCode.get
  }

  def showExpression_impl[A](value: Expr[A])(using Quotes): Expr[String] = {
    import quotes.reflect._
    Expr(showExpr(value))
  }
}
