%generate E_MOTRM1:Moved(this.Number, this.Direction);
[count] = E_MOTR1:Get_Use[this.Number]
if count >= 2 then
  %generate E_MOTRM2:Service_Needed(this.Number);
endif
