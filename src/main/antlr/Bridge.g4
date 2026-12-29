/*
 * Bridges between two Shlaer-Mellor domains (.slb files).
 *
 * Indented lines belong to the mapping above them. They hold ASL, which is parsed with its own grammar.
 */
grammar Bridge;

bridge
    : NEWLINE* BRIDGE WORD TEXT? eol domain domain (event_mapping | operation_mapping)* EOF
    ;

domain
    : DOMAIN WORD TEXT eol
    ;

// An external event of one domain becomes an event of the other one.
event_mapping
    : EVENT source = event_key '->' target = event_key WHEN? (TO_COUNTERPART | AS_COUNTERPART | TO)? ASL_LINE* eol
    ;

// The action runs in the domain that does not declare the operation.
operation_mapping
    : OPERATION event_key ASL_LINE* eol
    ;

// The domain is only needed if both have such a key.
event_key
    : (domain_key = WORD '.')? key = WORD (':' name = WORD)?
    ;

eol
    : NEWLINE+
    | EOF
    ;

BRIDGE
    : 'bridge'
    ;

DOMAIN
    : 'domain'
    ;

EVENT
    : 'event'
    ;

OPERATION
    : 'operation'
    ;

WORD
    : [A-Za-z] [A-Za-z0-9_]*
    ;

TEXT
    : '"' ~["\r\n]* '"'
    ;

QUOTE
    : '"'
    ;

// Each of these is a whole line, with the line break before it. For lines of the same length the first rule wins.
COMMENT_LINE
    : INDENT '#' REST -> channel(HIDDEN)
    ;

WHEN
    : INDENT 'when' [ \t]+ REST
    ;

TO_COUNTERPART
    : INDENT 'to' [ \t]+ 'counterpart' [ \t]* ('#' REST)?
    ;

AS_COUNTERPART
    : INDENT 'as' [ \t]+ 'counterpart' [ \t]* ('#' REST)?
    ;

TO
    : INDENT 'to' [ \t]+ REST
    ;

ASL_LINE
    : INDENT ~[ \t\r\n] REST
    ;

fragment INDENT
    : (EOL [ \t]*)* EOL [ \t]+
    ;

fragment REST
    : ~[\r\n]*
    ;

fragment EOL
    : '\r'? '\n'
    | '\r'
    ;

// With the byte order mark that some editors put at the start of a file.
WHITESPACE
    : [ \t\uFEFF]+ -> skip
    ;

COMMENT
    : '#' ~[\r\n]* -> channel(HIDDEN)
    ;

NEWLINE
    : ('\r'? '\n' | '\r')+
    ;

OTHER
    : .
    ;
