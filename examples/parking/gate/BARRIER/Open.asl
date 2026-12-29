this.Cars_passed = this.Cars_passed + 1
%generate E_GATEB1:Open_Barrier(this.Number);
if this.Open_timer = UNDEFINED then
  [this.Open_timer] = Create_Timer[]
endif
%generate TIM1:Set_Timer(5, GATEB4, this); to this.Open_timer
