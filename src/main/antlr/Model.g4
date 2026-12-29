/*
 * Shlaer-Mellor models (.slm files): the objects, attributes, relationships and state models of one domain.
 *
 * Names are checked after parsing, because the naming rules depend on what is named.
 */
grammar Model;

model
    : NEWLINE* domain (enumeration | object | domain_operation | relationship)* EOF
    ;

domain
    : DOMAIN WORD TEXT? eol
    ;

enumeration
    : ENUM type_name ':' WORD (',' WORD)* eol
    ;

object
    : SINGLETON? OBJECT WORD ('(' key = WORD ')')? TEXT? eol (attribute | event | creation | object_operation)* state*
    ;

attribute
    : WORD type_name (IDENTIFIER INTEGER?)? TEXT? eol
    ;

event
    : EXTERNAL? EVENT key = WORD ':' WORD '(' (parameter (',' parameter)*)? ')' eol
    ;

// An event that is sent without a receiver and creates an instance.
creation
    : CREATE event_key = WORD '->' target = WORD eol
    ;

// A static operation belongs to the object, not to one of its instances.
object_operation
    : STATIC? OPERATION signature
    ;

// A system invokes the initial operations when it is created. The application invokes an interface operation. The application or another domain supplies an external operation.
domain_operation
    : (DOMAIN | INITIAL | INTERFACE | EXTERNAL) OPERATION signature
    ;

signature
    : key = WORD ':' name = WORD '(' (inputs += parameter (',' inputs += parameter)*)? ')' (
        '->' '(' outputs += parameter (',' outputs += parameter)* ')'
    )? TEXT? eol
    ;

// {name} is a set of instances.
parameter
    : WORD type_name
    | '{' WORD '}' type_name
    ;

// The first state is the one that new instances are in, unless an event created them. An instance is deleted after the
// action of a final state.
state
    : FINAL? STATE WORD TEXT? eol transition*
    ;

transition
    : event_key = WORD ('->' target = WORD | IGNORED) eol
    ;

type_name
    : WORD ('.' WORD)?
    ;

relationship
    : RELATIONSHIP WORD ':' (association | specialisation) eol
    ;

// optional many DOG "is owned by" one OWNER "owns": the text after an object leads to the other object.
association
    : association_end association_end (USING WORD)?
    ;

association_end
    : OPTIONAL? (ONE | MANY) WORD TEXT
    ;

specialisation
    : supertype = WORD IS WORD ('|' WORD)*
    ;

eol
    : NEWLINE+
    | EOF
    ;

DOMAIN
    : 'domain'
    ;

ENUM
    : 'enum'
    ;

SINGLETON
    : 'singleton'
    ;

OBJECT
    : 'object'
    ;

IDENTIFIER
    : 'identifier'
    ;

EXTERNAL
    : 'external'
    ;

INITIAL
    : 'initial'
    ;

INTERFACE
    : 'interface'
    ;

EVENT
    : 'event'
    ;

CREATE
    : 'create'
    ;

STATIC
    : 'static'
    ;

OPERATION
    : 'operation'
    ;

FINAL
    : 'final'
    ;

STATE
    : 'state'
    ;

IGNORED
    : 'ignored'
    ;

RELATIONSHIP
    : 'relationship'
    ;

OPTIONAL
    : 'optional'
    ;

ONE
    : 'one'
    ;

MANY
    : 'many'
    ;

USING
    : 'using'
    ;

IS
    : 'is'
    ;

INTEGER
    : [0-9]+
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

CONTINUATION
    : '\\' [ \t]* ('\r'? '\n' | '\r') -> skip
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
