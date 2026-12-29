if colour = RED then
  this.Log = "red "
endif
other.Log = "seen"
%generate MACHW1:Next(); to this
$INLINE
self.set("Log", self.get("Log") + asl::Value(factor.is<double>() ? "real " : "?"));
$ENDINLINE
