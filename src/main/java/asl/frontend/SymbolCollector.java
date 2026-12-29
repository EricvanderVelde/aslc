package asl.frontend;

import asl.frontend.Symbol.Kind;
import asl.grammar.ASLBaseVisitor;
import asl.grammar.ASLParser.*;
import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.TerminalNode;

/** Lists the names in a parse tree. Works on trees with syntax errors, so an editor keeps its symbols. */
final class SymbolCollector extends ASLBaseVisitor<Void> {
    private final SourceText source;
    private final List<Symbol> symbols = new ArrayList<>();

    private SymbolCollector(SourceText source) {
        this.source = source;
    }

    static List<Symbol> collect(AslContext tree, SourceText source) {
        SymbolCollector collector = new SymbolCollector(source);
        collector.visit(tree);
        return List.copyOf(collector.symbols);
    }

    /** Skips contexts that error recovery left empty or filled with an invented or unexpected token. */
    private void add(Kind kind, ParserRuleContext context, boolean definition) {
        if (context.exception == null && context.getStart() != null && context.getStop() != null
                && context.getStart().getTokenIndex() >= 0
                && context.getStop().getTokenIndex() >= context.getStart().getTokenIndex()
                && context.children.stream().noneMatch(ErrorNode.class::isInstance)) {
            symbols.add(new Symbol(kind, context.getText(), source.span(context), definition));
        }
    }

    private void add(Kind kind, String name, Token token) {
        if (token.getTokenIndex() >= 0) {
            symbols.add(new Symbol(kind, name, source.span(token), false));
        }
    }

    @Override
    public Void visitVariable(VariableContext c) {
        boolean set = c.getParent() instanceof Set_variableContext;
        ParserRuleContext holder = set ? c.getParent().getParent() : c.getParent();
        add(set ? Kind.SET : Kind.VARIABLE, c, holder instanceof Target_variableContext || holder instanceof Target_setContext);
        return null;
    }

    @Override
    public Void visitObject_name(Object_nameContext c) {
        add(Kind.OBJECT, c, false);
        return null;
    }

    @Override
    public Void visitAttribute(AttributeContext c) {
        add(Kind.ATTRIBUTE, c, false);
        return null;
    }

    @Override
    public Void visitMember_name(Member_nameContext c) {
        add(Kind.MEMBER, c, c.getParent() instanceof Struct_memberContext);
        return null;
    }

    @Override
    public Void visitStructure_field(Structure_fieldContext c) {
        visitChildren(c);
        TerminalNode member = c.LOWERCASE_ID() != null ? c.LOWERCASE_ID() : c.ON();
        if (member != null) {
            add(Kind.MEMBER, member.getText(), member.getSymbol());
        }
        return null;
    }

    @Override
    public Void visitStruct_type(Struct_typeContext c) {
        add(Kind.STRUCTURE, c, c.getParent() instanceof Struct_definitionContext);
        return null;
    }

    @Override
    public Void visitEnum_value(Enum_valueContext c) {
        add(Kind.ENUM, c, false);
        return null;
    }

    @Override
    public Void visitRelationship_spec(Relationship_specContext c) {
        if (c.R_NUMBER() != null) {
            add(Kind.RELATIONSHIP, c.R_NUMBER().getText(), c.R_NUMBER().getSymbol());
        }
        return visitChildren(c);
    }

    @Override
    public Void visitSignature(SignatureContext c) {
        // The key identifies the event or operation; timers refer to events by key only.
        add(c.getParent() instanceof Event_generationContext ? Kind.EVENT : Kind.OPERATION,
                c.UPPERCASE_NUMBER_ID() == null ? "" : c.UPPERCASE_NUMBER_ID().getText(), c.getStart());
        return null;
    }

    @Override
    public Void visitReturn_event(Return_eventContext c) {
        add(Kind.EVENT, c, false);
        return null;
    }
}
