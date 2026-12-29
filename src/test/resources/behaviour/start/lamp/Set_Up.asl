lamp = create LAMP with Number = 7
[count] = E_LAMP1:Get_Count[]
lamp.Seen = count
[lamp.Glow_timer] = Create_Timer[]
%generate TIM1:Set_Timer(10, LAMPL1, lamp); to lamp.Glow_timer
%generate E_LAMPL1:Created(7);
