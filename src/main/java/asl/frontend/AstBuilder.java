package asl.frontend;

import asl.ast.Expr;
import asl.ast.Expr.CompareOp;
import asl.ast.Expr.LiteralKind;
import asl.ast.Expr.SetVar;
import asl.ast.Expr.Step;
import asl.ast.Expr.Var;
import asl.ast.Span;
import asl.ast.Stmt;
import asl.grammar.ASLParser.*;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;

/** Converts an error-free ANTLR parse tree to the AST. Nothing after this class depends on the grammar. */
final class AstBuilder {
    private final SourceText source;

    AstBuilder(SourceText source) {
        this.source = source;
    }

    List<Stmt> build(AslContext context) {
        return context.statement().stream().map(this::statement).toList();
    }

    private List<Stmt> block(BlockContext context) {
        return context.statement().stream().map(this::statement).toList();
    }

    private Stmt statement(StatementContext context) {
        ParserRuleContext child = (ParserRuleContext) context.getChild(0);
        Span span = source.span(child);
        return switch (child) {
            case Assignment_statementContext c -> new Stmt.Assign(
                    c.target_variable() != null ? variable(c.target_variable().variable()) : attribute(c.object_attribute()),
                    expression(c.expression()), span);
            case Create_statementContext c -> new Stmt.Create(
                    c.target_variable() != null ? variable(c.target_variable().variable()) : self(c.THIS()),
                    c.UNIQUE() != null, c.object_name().getText(),
                    c.attribute_assignment().stream()
                            .map(a -> new Stmt.AttributeValue(a.attribute().getText(), expression(a.expression())))
                            .toList(),
                    span);
            case Delete_statementContext c ->
                    new Stmt.Delete(c.variable() != null ? variable(c.variable()) : self(c.THIS()), span);
            case Find_instance_statementContext c -> new Stmt.FindInstance(
                    variable(c.target_variable().variable()), c.FIND_ONLY() != null,
                    text(c.object_name()), c.set_variable() == null ? null : set(c.set_variable()),
                    where(c.where_clause()), span);
            case Find_set_statementContext c -> new Stmt.FindSet(
                    set(c.target_set().set_variable()), text(c.object_name()),
                    c.set_variable() == null ? null : set(c.set_variable()),
                    where(c.where_clause()), order(c.order_clause()), span);
            case Order_setContext c -> new Stmt.FindSet(
                    set(c.target_set().set_variable()), null, set(c.set_variable()), null, order(c.order_clause()), span);
            case Relationship_navigationContext c -> new Stmt.Navigate(
                    c.target_variable() != null ? variable(c.target_variable().variable()) : set(c.target_set().set_variable()),
                    c.variable() != null ? variable(c.variable())
                            : c.set_variable() != null ? set(c.set_variable()) : self(c.THIS()),
                    c.relationship_spec().stream().map(this::step).toList(),
                    where(c.where_clause()), order(c.order_clause()), span);
            case Associative_relationship_navigationContext c -> new Stmt.NavigateAssociation(
                    variable(c.target_variable().variable()), instance(c.instance(0)), instance(c.instance(1)),
                    step(c.relationship_spec()), span);
            case Relationship_linkContext c -> new Stmt.Link(
                    instance(c.instance(0)), step(c.relationship_spec()), instance(c.instance(1)),
                    c.variable() == null ? null : variable(c.variable()), span);
            case Relationship_unlinkContext c -> new Stmt.Unlink(
                    instance(c.instance(0)), step(c.relationship_spec()), instance(c.instance(1)), span);
            case Event_generationContext c -> new Stmt.Generate(
                    c.signature().UPPERCASE_NUMBER_ID().getText(), c.signature().LEADING_UPPERCASE_ID().getText(),
                    c.event_parameter().stream().map(p -> value(p.value())).toList(),
                    c.instance() == null ? null : instance(c.instance()), span);
            case Operation_invocationContext c -> new Stmt.Invoke(
                    c.output_parameter().stream().map(this::output).toList(),
                    c.signature().UPPERCASE_NUMBER_ID().getText(), c.signature().LEADING_UPPERCASE_ID().getText(),
                    c.input_parameter().stream().map(this::input).toList(),
                    c.instance() == null ? null : instance(c.instance()), span);
            case Timer_creationContext c -> new Stmt.TimerCreate(
                    c.target_variable() != null ? variable(c.target_variable().variable()) : attribute(c.object_attribute()), span);
            case Timer_deletionContext c -> new Stmt.TimerDelete(timer(c.timer_id()), span);
            case Timer_setContext c -> new Stmt.TimerSet(
                    c.TIM1() != null ? Stmt.TimerKind.RELATIVE
                            : c.TIM3() != null ? Stmt.TimerKind.RECURRING : Stmt.TimerKind.ABSOLUTE,
                    c.timer_argument().stream().map(this::timerArgument).toList(),
                    c.return_event().getText(), instance(c.instance()), timer(c.timer_id()), span);
            case Timer_resetContext c -> new Stmt.TimerReset(timer(c.timer_id()), span);
            case Set_operationContext c -> new Stmt.SetOperation(
                    set(c.target_set().set_variable()),
                    c.UNIQUE() != null ? Stmt.SetOp.UNIQUE
                            : c.UNION_OF() != null ? Stmt.SetOp.UNION
                            : c.DISUNION_OF() != null ? Stmt.SetOp.DISUNION
                            : c.INTERSECTION_OF() != null ? Stmt.SetOp.INTERSECTION : Stmt.SetOp.DIFFERENCE,
                    set(c.set_variable(0)), c.set_variable().size() > 1 ? set(c.set_variable(1)) : null, span);
            case Struct_definitionContext c -> new Stmt.DefineStructure(
                    c.struct_type().getText(),
                    c.struct_member().stream()
                            .map(m -> new Stmt.Member(m.member_name().getText(), m.member_type().getText(), source.span(m.member_name())))
                            .toList(),
                    span);
            case Struct_instantiationContext c ->
                    new Stmt.InstantiateStructure(set(c.target_set().set_variable()), c.struct_type().getText(), span);
            case Struct_assemblyContext c -> new Stmt.Append(
                    c.input_parameter().stream().map(this::input).toList(), set(c.set_variable()), order(c.order_clause()), span);
            case Struct_for_loopContext c -> new Stmt.ForStructure(
                    c.loop_target().stream()
                            .map(t -> t.target_variable() != null
                                    ? (Expr) variable(t.target_variable().variable()) : set(t.target_set().set_variable()))
                            .toList(),
                    set(c.set_variable()), block(c.block()), span);
            case Switch_statementContext c -> new Stmt.Switch(
                    c.variable() != null ? variable(c.variable()) : attribute(c.object_attribute()),
                    c.switch_case().stream().map(k -> new Stmt.Case(constant(k.constant()), block(k.block()))).toList(),
                    c.block() == null ? null : block(c.block()), span);
            case If_statementContext c -> new Stmt.If(
                    condition(c.condition()), block(c.block(0)), c.ELSE() == null ? null : block(c.block(1)), span);
            case For_loopContext c -> new Stmt.For(
                    variable(c.target_variable().variable()), set(c.set_variable()), block(c.block()), span);
            case Loop_statementContext c -> new Stmt.Loop(block(c.block()), span);
            case Break_statementContext c ->
                    new Stmt.Break(c.condition() == null ? null : condition(c.condition()), span);
            case Native_language_sectionContext c -> new Stmt.Inline(nativeCode(c.getText()), span);
            default -> throw new IllegalStateException("unhandled statement " + child.getClass().getSimpleName());
        };
    }

    /** Removes the $INLINE line and the $ENDINLINE marker. */
    private static String nativeCode(String section) {
        String body = section.substring("$INLINE".length(), section.length() - "$ENDINLINE".length());
        return body.replace("\r\n", "\n").replace('\r', '\n').replaceFirst("^[ \t]*\n", "").replaceFirst("[ \t]*$", "");
    }

    private Expr expression(ExpressionContext context) {
        return switch (context) {
            case ParenExprContext c -> expression(c.expression());
            case ArithmeticExprContext c -> new Expr.Arithmetic(
                    c.op.getText().charAt(0), expression(c.expression(0)), expression(c.expression(1)), source.span(c));
            case CountofExprContext c -> c.set_variable() != null
                    ? new Expr.Countof(set(c.set_variable()), null, source.span(c))
                    : new Expr.Countof(c.variable() != null ? variable(c.variable()) : self(c.THIS()),
                            step(c.relationship_spec()), source.span(c));
            case ValueExprContext c -> value(c.value());
            default -> throw new IllegalStateException("unhandled expression " + context.getClass().getSimpleName());
        };
    }

    private Expr condition(ConditionContext context) {
        Span span = source.span(context);
        return switch (context) {
            case ParenCondContext c -> condition(c.condition());
            case CompareCondContext c ->
                    new Expr.Compare(operator(c.logical_operator()), expression(c.expression(0)), expression(c.expression(1)), span);
            case NotCondContext c -> new Expr.Not(condition(c.condition()), span);
            case AndCondContext c -> new Expr.And(condition(c.condition(0)), condition(c.condition(1)), span);
            case OrCondContext c -> new Expr.Or(condition(c.condition(0)), condition(c.condition(1)), span);
            case ValueCondContext c -> expression(c.expression());
            default -> throw new IllegalStateException("unhandled condition " + context.getClass().getSimpleName());
        };
    }

    private Expr where(Where_clauseContext context) {
        return context == null ? null : where(context.where_condition());
    }

    private Expr where(Where_conditionContext context) {
        Span span = source.span(context);
        return switch (context) {
            case ParenWhereContext c -> where(c.where_condition());
            case CompareWhereContext c -> new Expr.Compare(operator(c.logical_operator()),
                    new Expr.Field(c.field().getText(), source.span(c.field())), expression(c.expression()), span);
            case AndWhereContext c -> new Expr.And(where(c.where_condition(0)), where(c.where_condition(1)), span);
            case OrWhereContext c -> new Expr.Or(where(c.where_condition(0)), where(c.where_condition(1)), span);
            default -> throw new IllegalStateException("unhandled condition " + context.getClass().getSimpleName());
        };
    }

    private static CompareOp operator(Logical_operatorContext context) {
        return switch (context.getText()) {
            case "=", "equals" -> CompareOp.EQ;
            case "!=", "not-equals" -> CompareOp.NE;
            case "<", "less-than" -> CompareOp.LT;
            case ">", "greater-than" -> CompareOp.GT;
            case "<=" -> CompareOp.LE;
            case ">=" -> CompareOp.GE;
            default -> throw new IllegalStateException("unhandled operator " + context.getText());
        };
    }

    private static Stmt.Order order(Order_clauseContext context) {
        return context == null ? null : new Stmt.Order(context.field().getText(), context.REVERSE_ORDERED_BY() != null);
    }

    private Expr value(ValueContext c) {
        if (c.variable() != null) {
            return variable(c.variable());
        }
        if (c.object_attribute() != null) {
            return attribute(c.object_attribute());
        }
        if (c.structure_field() != null) {
            Structure_fieldContext field = c.structure_field();
            return new Expr.Attr(variable(field.variable()), field.getStop().getText(), source.span(field));
        }
        if (c.constant() != null) {
            return constant(c.constant());
        }
        Span span = source.span(c);
        if (c.THIS() != null) {
            return new Expr.This(span);
        }
        if (c.UNDEFINED() != null) {
            return new Expr.Undefined(span);
        }
        return c.CURRENT_DATE() != null ? new Expr.CurrentDate(span) : new Expr.CurrentTime(span);
    }

    private Expr constant(ConstantContext c) {
        Span span = source.span(c);
        if (c.text_string() != null) {
            return new Expr.Literal(LiteralKind.TEXT, unescape(c.getText()), span);
        }
        LiteralKind kind = c.INTEGER_VALUE() != null ? LiteralKind.INTEGER
                : c.REAL_VALUE() != null ? LiteralKind.REAL
                : c.BOOLEAN_VALUE() != null ? LiteralKind.BOOLEAN
                : c.DATE_VALUE() != null ? LiteralKind.DATE
                : c.TIME_VALUE() != null ? LiteralKind.TIME : LiteralKind.ENUM;
        return new Expr.Literal(kind, c.getText(), span);
    }

    private static String unescape(String quoted) {
        StringBuilder result = new StringBuilder();
        for (int i = 1; i < quoted.length() - 1; i++) {
            char c = quoted.charAt(i);
            if (c == '\\') {
                c = switch (quoted.charAt(++i)) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    default -> quoted.charAt(i);
                };
            }
            result.append(c);
        }
        return result.toString();
    }

    private Step step(Relationship_specContext c) {
        String role = c.LOWERCASE_TEXT() == null ? null : unescape(c.LOWERCASE_TEXT().getText());
        return new Step(c.R_NUMBER().getText(), text(c.object_name()), role);
    }

    private Expr output(Output_parameterContext c) {
        if (c.target_variable() != null) {
            return variable(c.target_variable().variable());
        }
        return c.target_set() != null ? set(c.target_set().set_variable()) : attribute(c.object_attribute());
    }

    private Expr input(Input_parameterContext c) {
        return c.value() != null ? value(c.value()) : set(c.set_variable());
    }

    private Expr timer(Timer_idContext c) {
        return c.variable() != null ? variable(c.variable()) : attribute(c.object_attribute());
    }

    private Expr timerArgument(Timer_argumentContext c) {
        if (c.variable() != null) {
            return variable(c.variable());
        }
        return c.object_attribute() != null ? attribute(c.object_attribute())
                : new Expr.Literal(LiteralKind.INTEGER, c.getText(), source.span(c));
    }

    private Expr instance(InstanceContext c) {
        return c.variable() != null ? variable(c.variable()) : self(c.THIS());
    }

    private Expr attribute(Object_attributeContext c) {
        return new Expr.Attr(c.variable() != null ? variable(c.variable()) : self(c.THIS()),
                c.attribute().getText(), source.span(c));
    }

    private Expr self(TerminalNode token) {
        return new Expr.This(source.span(token.getSymbol()));
    }

    private Var variable(VariableContext c) {
        return new Var(c.getText(), source.span(c));
    }

    private SetVar set(Set_variableContext c) {
        return new SetVar(c.variable().getText(), source.span(c.variable()));
    }

    private static String text(ParserRuleContext context) {
        return context == null ? null : context.getText();
    }
}
