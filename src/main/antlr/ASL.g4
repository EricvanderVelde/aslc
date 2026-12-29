/*
Part of CEDAR: the Common Event Driven Application Runtime project.
Copyright 2021 Ultra Electronics Limited, trading as Precision Control Systems (dpmai@ultra-pcs.com)
SPDX-License-Identifier: GPL-3.0-or-later

Source: https://github.com/antlr/grammars-v4/tree/master/asl

Modified December 2026 for use in a compiler. The changes are:
  - Expressions and conditions use left-recursive rules, so that precedence, associativity and
    parentheses are represented in the parse tree. Parentheses must balance.
    Precedence, high to low: * /, + -, comparison, not, and, or.
  - $INLINE sections produce a token (they were skipped by the lexer).
  - A comment no longer consumes the line break that ends the statement before it.
  - '-' is always a separate token, so that "x -1" is a subtraction.
  - Alternatives that matched the same input (e.g. object, domain and bridge operations) are merged.
  - break and breakif are statements, so they can also be nested in an if within a loop.
  - An operation can be invoked on an instance: [x] = KEY1:Name[y] on z
    'on' can still be the name of a variable, a structure or a member.
  - Blocks can be empty, and the last line does not need a line break.
  - A member of a structure can have a type without an object before it.
  - target_variable and target_set mark the places where a variable is assigned.
*/

grammar ASL;

/*
 * Parser Rules
 */

asl
    : NEWLINE* statement* EOF
    ;

statement
    : (
        assignment_statement
        | create_statement
        | delete_statement
        | find_instance_statement
        | find_set_statement
        | order_set
        | relationship_navigation
        | associative_relationship_navigation
        | relationship_link
        | relationship_unlink
        | event_generation
        | operation_invocation
        | timer_creation
        | timer_deletion
        | timer_set
        | timer_reset
        | set_operation
        | struct_definition
        | struct_instantiation
        | struct_assembly
        | struct_for_loop
        | switch_statement
        | if_statement
        | for_loop
        | loop_statement
        | break_statement
        | native_language_section
    ) (NEWLINE+ | EOF)
    ;

block
    : statement*
    ;

assignment_statement
    : (target_variable | object_attribute) '=' expression
    ;

expression
    : '(' expression ')'                                                            # ParenExpr
    | expression op = ('*' | '/') expression                                        # ArithmeticExpr
    | expression op = ('+' | '-') expression                                        # ArithmeticExpr
    | COUNTOF (set_variable | (variable | THIS) '->' relationship_spec)             # CountofExpr
    | value                                                                         # ValueExpr
    ;

value
    : variable
    | object_attribute
    | structure_field
    | constant
    | THIS
    | UNDEFINED
    | CURRENT_DATE
    | CURRENT_TIME
    ;

condition
    : '(' condition ')'                             # ParenCond
    | expression logical_operator expression        # CompareCond
    | ('!' | NOT) condition                         # NotCond
    | condition ('&' | AND) condition               # AndCond
    | condition ('|' | OR) condition                # OrCond
    | expression                                    # ValueCond
    ;

// The left-hand side names an attribute (or structure member) of the candidate.
where_condition
    : '(' where_condition ')'                               # ParenWhere
    | field logical_operator expression                     # CompareWhere
    | where_condition ('&' | AND) where_condition           # AndWhere
    | where_condition ('|' | OR) where_condition            # OrWhere
    ;

where_clause
    : WHERE where_condition
    ;

order_clause
    : (ORDERED_BY | REVERSE_ORDERED_BY) field
    ;

field
    : attribute
    | member_name
    ;

logical_operator
    : EQ
    | NEQ
    | EQUALS
    | NOT_EQUALS
    | LT
    | GT
    | LTE
    | GTE
    | LESS_THAN
    | GREATER_THAN
    ;

create_statement
    : (target_variable | THIS) '=' CREATE UNIQUE? object_name (
        WITH attribute_assignment ('&' attribute_assignment)*
    )?
    ;

attribute_assignment
    : attribute '=' expression
    ;

delete_statement
    : DELETE (variable | THIS)
    ;

find_instance_statement
    : target_variable '=' (FIND_ONE | FIND_ONLY) (object_name | set_variable) where_clause?
    ;

find_set_statement
    : target_set '=' (
        FIND object_name where_clause
        | FIND? set_variable where_clause
        | FIND_ALL object_name
    ) order_clause?
    ;

order_set
    : target_set '=' set_variable order_clause
    ;

relationship_navigation
    : (target_variable | target_set) '=' (variable | set_variable | THIS) ('->' relationship_spec)+ where_clause? order_clause?
    ;

associative_relationship_navigation
    : target_variable '=' instance AND instance '->' relationship_spec
    ;

instance
    : variable
    | THIS
    ;

relationship_link
    : LINK instance relationship_spec instance (USING variable)?
    ;

relationship_unlink
    : UNLINK instance relationship_spec instance
    ;

relationship_spec
    : R_NUMBER (DOT (object_name | LOWERCASE_TEXT))?
    ;

// Without a target the event is external: a bridge decides who receives it.
event_generation
    : GENERATE signature '(' (event_parameter (',' event_parameter)*)? ')' ';' (TO instance)?
    ;

event_parameter
    : value
    ;

signature
    : UPPERCASE_NUMBER_ID ':' LEADING_UPPERCASE_ID
    ;

operation_invocation
    : '[' (output_parameter (',' output_parameter)*)? ']' '=' signature '[' (
        input_parameter (',' input_parameter)*
    )? ']' (ON instance)?
    ;

output_parameter
    : target_variable
    | target_set
    | object_attribute
    ;

input_parameter
    : value
    | set_variable
    ;

timer_creation
    : '[' (target_variable | object_attribute) ']' '=' CREATE_TIMER '[' ']'
    ;

timer_deletion
    : '[' ']' '=' DELETE_TIMER '[' timer_id ']'
    ;

/*
TIM1: seconds; TIM3: start, period; TIM10: year, month, day, hour, minute, second.
*/
timer_set
    : GENERATE TIM1 '(' timer_argument ',' return_event ',' instance ')' ';' TO timer_id
    | GENERATE TIM3 '(' timer_argument ',' timer_argument ',' return_event ',' instance ')' ';' TO timer_id
    | GENERATE TIM10 '(' timer_argument ',' timer_argument ',' timer_argument ',' timer_argument ',' timer_argument ',' timer_argument ','
        return_event ',' instance ')' ';' TO timer_id
    ;

timer_reset
    : GENERATE TIM2 '(' ')' ';' TO timer_id
    ;

timer_id
    : variable
    | object_attribute
    ;

timer_argument
    : variable
    | object_attribute
    | '-'? INTEGER_VALUE
    ;

return_event
    : UPPERCASE_NUMBER_ID
    ;

set_operation
    : target_set '=' UNIQUE set_variable
    | target_set '=' (UNION_OF | DISUNION_OF | INTERSECTION_OF) set_variable AND set_variable
    | target_set '=' set_variable NOT_IN set_variable
    ;

struct_definition
    : DEFINE STRUCTURE struct_type NEWLINE+ struct_member+ ENDDEFINE
    ;

struct_member
    : member_name member_type NEWLINE+
    ;

member_name
    : LOWERCASE_ID
    | LOWERCASE_NUMBER_ID
    | ON
    ;

member_type
    : INTEGER
    | REAL
    | BOOLEAN
    | TEXT
    | DATE
    | TIME
    | struct_type
    | user_defined_type
    ;

struct_instantiation
    : target_set IS struct_type
    ;

struct_assembly
    : APPEND '[' input_parameter (',' input_parameter)* ']' TO set_variable order_clause?
    ;

struct_for_loop
    : FOR '[' loop_target (',' loop_target)* ']' IN set_variable DO NEWLINE+ block ENDFOR
    ;

loop_target
    : target_variable
    | target_set
    ;

struct_type
    : LOWERCASE_ID
    | LOWERCASE_NUMBER_ID
    | ON
    | LEADING_FIRST_UPPERCASE_ID '.' (LOWERCASE_ID | ON)
    ;

switch_statement
    : SWITCH (variable | object_attribute) NEWLINE+ switch_case+ (DEFAULT NEWLINE+ block)? ENDSWITCH
    ;

switch_case
    : CASE constant NEWLINE+ block
    ;

if_statement
    : IF condition THEN NEWLINE+ block (ELSE NEWLINE+ block)? ENDIF
    ;

for_loop
    : FOR target_variable IN set_variable DO NEWLINE+ block ENDFOR
    ;

loop_statement
    : LOOP NEWLINE+ block ENDLOOP
    ;

break_statement
    : BREAK
    | BREAKIF condition
    ;

native_language_section
    : NATIVE_LANGUAGE
    ;

target_variable
    : variable
    ;

target_set
    : set_variable
    ;

set_variable
    : '{' variable '}'
    ;

variable
    : LOWERCASE_ID
    | LOWERCASE_NUMBER_ID
    | ON
    ;

object_name
    : UPPERCASE_ID
    ;

/*
Attribute names with a leading uppercase letter for the first word only are
allowed but for consistency with event names and operation names, this should
be changed to enforce a leading uppercase letter for all words in the future.
*/
attribute
    : LEADING_FIRST_UPPERCASE_ID
    | LEADING_UPPERCASE_ID
    | UPPERCASE_ID
    | INSTANCE_ID
    | INTEGER
    | REAL
    | BOOLEAN
    | TEXT
    | DATE
    ;

object_attribute
    : (variable | THIS) '.' attribute
    ;

structure_field
    : variable '.' (LOWERCASE_ID | ON)
    ;

constant
    : '-'? (INTEGER_VALUE | REAL_VALUE)
    | BOOLEAN_VALUE
    | text_string
    | enum_value
    | DATE_VALUE
    | TIME_VALUE
    ;

text_string
    : LOWERCASE_TEXT
    | OTHER_TEXT
    ;

enum_value
    : UPPERCASE_ID
    | UPPERCASE_OR_NUMBER_ID
    ;

user_defined_type
    : (UPPERCASE_ID '.')? (LEADING_FIRST_UPPERCASE_ID | LEADING_UPPERCASE_ID | UPPERCASE_ID)
    ;

/*
 * Lexer Rules
 */

fragment LOWERCASE
    : [a-z]
    ;

fragment UPPERCASE
    : [A-Z]
    ;

fragment DIGIT
    : [0-9]
    ;

THIS
    : 'this'
    ;

ON
    : 'on'
    ;

CREATE
    : 'create'
    ;

UNIQUE
    : 'unique'
    ;

WITH
    : 'with'
    ;

DELETE
    : 'delete'
    ;

UNDEFINED
    : 'UNDEFINED'
    ;

FIND_ONLY
    : 'find-only'
    ;

FIND_ONE
    : 'find-one'
    ;

FIND_ALL
    : 'find-all'
    ;

FIND
    : 'find'
    ;

WHERE
    : 'where'
    ;

EQUALS
    : 'equals'
    ;

NOT_EQUALS
    : 'not-equals'
    ;

LESS_THAN
    : 'less-than'
    ;

GREATER_THAN
    : 'greater-than'
    ;

REVERSE_ORDERED_BY
    : 'reverse ordered by'
    ;

ORDERED_BY
    : 'ordered by'
    ;

COUNTOF
    : 'countof'
    ;

AND
    : 'and'
    ;

OR
    : 'or'
    ;

NOT
    : 'not'
    ;

LINK
    : 'link'
    ;

USING
    : 'using'
    ;

UNLINK
    : 'unlink'
    ;

RELATIONSHIP_TRAVERSAL
    : '->'
    ;

GENERATE
    : '%generate'
    ;

TO
    : 'to'
    ;

CREATE_TIMER
    : 'Create_Timer'
    ;

DELETE_TIMER
    : 'Delete_Timer'
    ;

TIM10
    : 'TIM10:Set_Absolute_Timer'
    ;

TIM1
    : 'TIM1:Set_Timer'
    ;

TIM2
    : 'TIM2:Reset_Timer'
    ;

TIM3
    : 'TIM3:Set_Chimer'
    ;

CURRENT_DATE
    : 'current-date'
    ;

CURRENT_TIME
    : 'current-time'
    ;

SWITCH
    : 'switch'
    ;

CASE
    : 'case'
    ;

DEFAULT
    : 'default'
    ;

ENDSWITCH
    : 'endswitch'
    ;

IF
    : 'if'
    ;

THEN
    : 'then'
    ;

ELSE
    : 'else'
    ;

ENDIF
    : 'endif'
    ;

FOR
    : 'for'
    ;

IN
    : 'in'
    ;

DO
    : 'do'
    ;

ENDFOR
    : 'endfor'
    ;

BREAK
    : 'break'
    ;

BREAKIF
    : 'breakif'
    ;

LOOP
    : 'loop'
    ;

ENDLOOP
    : 'endloop'
    ;

INLINE
    : '$INLINE'
    ;

END_INLINE
    : '$ENDINLINE'
    ;

DEFINE
    : 'define'
    ;

STRUCTURE
    : 'structure'
    ;

ENDDEFINE
    : 'enddefine'
    ;

IS
    : 'is'
    ;

APPEND
    : 'append'
    ;

INTEGER
    : 'Integer'
    ;

REAL
    : 'Real'
    ;

BOOLEAN
    : 'Boolean'
    ;

TEXT
    : 'Text'
    ;

DATE
    : 'Date'
    ;

TIME
    : 'Time_of_Day'
    ;

NEQ
    : '!='
    ;

EQ
    : '='
    ;

LTE
    : '<='
    ;

GTE
    : '>='
    ;

LT
    : '<'
    ;

GT
    : '>'
    ;

LOGICAL_AND
    : '&'
    ;

LOGICAL_OR
    : '|'
    ;

LOGICAL_NOT
    : '!'
    ;

L_PAREN
    : '('
    ;

R_PAREN
    : ')'
    ;

L_CURLY
    : '{'
    ;

R_CURLY
    : '}'
    ;

L_SQUARE
    : '['
    ;

R_SQUARE
    : ']'
    ;

UNDERSCORE
    : '_'
    ;

DOT
    : '.'
    ;

SEMI_COLON
    : ';'
    ;

COLON
    : ':'
    ;

COMMA
    : ','
    ;

HASH
    : '#'
    ;

BACKSLASH
    : '\\'
    ;

UNION_OF
    : 'union-of'
    ;

DISUNION_OF
    : 'disunion-of'
    ;

INTERSECTION_OF
    : 'intersection-of'
    ;

NOT_IN
    : 'not-in'
    ;

DATE_VALUE
    : DIGIT DIGIT DIGIT DIGIT '.' DIGIT DIGIT '.' DIGIT DIGIT
    ;

TIME_VALUE
    : DIGIT DIGIT ':' DIGIT DIGIT ':' DIGIT DIGIT
    ;

INTEGER_VALUE
    : DIGIT+
    ;

REAL_VALUE
    : DIGIT+ '.' DIGIT+
    ;

PLUS
    : '+'
    ;

MINUS
    : '-'
    ;

SLASH
    : '/'
    ;

STAR
    : '*'
    ;

BOOLEAN_VALUE
    : 'TRUE'
    | 'FALSE'
    ;

LOWERCASE_TEXT
    : '"' LOWERCASE+ (' ' LOWERCASE+)* '"'
    ;

OTHER_TEXT
    : '"' (~('"' | '\\' | '\r' | '\n') | '\\' ('\\' | '"' | 'r' | 'n' | 't'))* '"'
    ;

QUOTE
    : '"'
    ;

R_NUMBER
    : 'R' DIGIT+
    ;

INSTANCE_ID
    : 'instance_id'
    ;

UPPERCASE_ID
    : UPPERCASE+ ('_' UPPERCASE+)*
    ;

LOWERCASE_ID
    : LOWERCASE+ ('_' LOWERCASE+)*
    ;

LEADING_UPPERCASE_ID
    : UPPERCASE (UPPERCASE | LOWERCASE)* ('_' UPPERCASE (UPPERCASE | LOWERCASE)+)*
    ;

LEADING_FIRST_UPPERCASE_ID
    : UPPERCASE (UPPERCASE | LOWERCASE)* ('_' (UPPERCASE | LOWERCASE)+)*
    ;

UPPERCASE_NUMBER_ID
    : UPPERCASE+ ('_' UPPERCASE+)* DIGIT+
    ;

LOWERCASE_NUMBER_ID
    : LOWERCASE (LOWERCASE | DIGIT)* ('_' (LOWERCASE | DIGIT)+)*
    ;

UPPERCASE_OR_NUMBER_ID
    : UPPERCASE (UPPERCASE | DIGIT)* ('_' (UPPERCASE | DIGIT)+)*
    ;

NATIVE_LANGUAGE
    : INLINE [ \t]* NEWLINE .*? END_INLINE
    ;

CONTINUATION
    : BACKSLASH [ \t]* ('\r'? '\n' | '\r') -> skip
    ;

// With the byte order mark that some editors put at the start of a file.
WHITESPACE
    : [ \t\uFEFF]+ -> skip
    ;

COMMENT
    : HASH ~[\r\n]* -> channel(HIDDEN)
    ;

NEWLINE
    : ('\r'? '\n' | '\r')+
    ;

OTHER
    : .
    ;