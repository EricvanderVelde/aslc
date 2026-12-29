# Expressions: precedence, associativity and subtraction without a space
this.Precedence = 2 * 3 + 4
this.Left_assoc = 10 - 4 - 3
this.Parentheses = (1 + 2) * 3
n = 5   # a comment after a statement
this.No_space = n -1
this.Real_mix = 1.5 + 1
this.Text_sum = "a\"b" + "c"
this.Escapes = "tab\tline\nreturn\r\\é"
this.Input = limit
if (n = 1 & n = 2) | n = 5 then
  this.Grouping = TRUE
endif
if !(n = 5) and n = 1 then
  this.Not_binding = TRUE
endif

# Instances and searches
a = create unique ITEM with Number = 3 & Kind = RED
b = create ITEM with Number = 1 & Kind = BLUE
c = create ITEM with Number = 2 & Kind = RED
none = find-one ITEM where Number = 99
if none = UNDEFINED then
  this.Found_none = TRUE
endif
{red} = find ITEM where Kind = RED ordered by Number
{all} = find-all ITEM ordered by Number
{reversed} = {all} reverse ordered by Number
{others} = {all} not-in {red}
{one_side} = disunion-of {all} and {red}
this.Red_count = countof {red}
this.Others = countof {others}
this.One_side = countof {one_side}
order = 0
for item in {all} do
  order = order * 10 + item.Number
endfor
this.Order = order
order = 0
for item in {reversed} do
  order = order * 10 + item.Number
endfor
this.Reversed = order

# Relationships
use = create USE with Weight = 7
link a R1 b using use
link a R2."precedes" b
link b R2."precedes" c
other = a->R1
this.Linked = other.Number
assoc = a and b->R1.USE
this.Weight = assoc.Weight
last = a->R2."precedes"->R2."precedes"
this.Last = last.Number
back = b->R2."follows"
this.Back = back.Number
unlink a R1 b
this.After_unlink = countof a->R1
delete c
{left} = find-all ITEM
this.Left = countof {left}
this.Links_of_deleted = countof b->R2."precedes"

# Break inside a switch leaves the loop
count = 0
loop
  count = count + 1
  switch count
    case 3
      break
    default
      this.Last_default = count
  endswitch
endloop
this.Count = count

# Structures
define structure pair
  key Integer
  members Text
enddefine
{pairs} is pair
append [2, {red}] to {pairs} ordered by key
append [1, {all}] to {pairs} ordered by key
keys = 0
for [key, {members}] in {pairs} do
  keys = keys * 10 + key
  size = countof {members}
  this.Last_size = size
endfor
this.Keys = keys
{small} = {pairs} where key <= 1
for pair in {small} do
  this.Small = pair.key
endfor

# 'on' is also a word of the language: [x] = KEY1:Name[y] on z
define structure on
  on Integer
enddefine
{on} is on
append [2] to {on} ordered by on
append [1] to {on} ordered by on
{on} = {on} where on > 1
for [on] in {on} do
  this.On_split = on
endfor
for on in {on} do
  this.On_field = on.on
endfor

# C++ keywords as names, and native code
new = 1
class = new + 1
$INLINE
self.set("Native", class_ + asl::Value(40));
$ENDINLINE

# Operations, events and timers
[sum, this.Product] = CALC1:Sum_And_Product[3, 4]
this.Sum = sum
%generate SELF1:Finished(sum, UNDEFINED); to this
%generate OUT1:Report(sum);
[unused] = Create_Timer[]
%generate TIM1:Set_Timer(1, SELF9, this); to unused
[] = Delete_Timer[unused]
[past] = Create_Timer[]
%generate TIM1:Set_Timer(-5, SELF3, this); to past
[timer] = Create_Timer[]
%generate TIM3:Set_Chimer(5, 10, SELF2, this) ; to timer
