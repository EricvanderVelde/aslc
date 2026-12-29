space = UNDEFINED
{spaces} = find-all SPACE ordered by Number
for candidate in {spaces} do
  [free] = PARKS2:Is_Free[] on candidate
  if free = TRUE then
    space = candidate
    break
  endif
endfor
