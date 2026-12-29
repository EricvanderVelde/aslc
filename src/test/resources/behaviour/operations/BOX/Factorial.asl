if n < 2 then
  result = 1
else
  m = n - 1
  [rest] = STORB2:Factorial[m]
  result = n * rest
endif
