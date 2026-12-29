# Lets gdb show ASL values readably, and step over the runtime. Use it with code that was generated with aslc --debug:
#
#     gdb -x runtime/gdb/asl.py program
import gdb
import gdb.printing

UNDEFINED = "UNDEFINED"


def plain(value):
    """The content of a std::string."""
    return value["_M_dataplus"]["_M_p"].string(encoding="utf-8", errors="replace", length=int(value["_M_string_length"]))


def elements(vector):
    data = vector["_M_impl"]
    pointer = data["_M_start"]
    while pointer != data["_M_finish"]:
        yield pointer.dereference()
        pointer += 1


def entries(tree):
    """The keys and values of a std::map."""
    children = [value for _, value in gdb.default_visualizer(tree).children()]
    return zip(children[::2], children[1::2])


def content(value):
    """What an asl::Value contains, or None."""
    data = value["data_"]
    index = int(data["_M_index"])
    if index == 0 or index > 11:
        return None  # Also before it is initialised
    kind = data.type.strip_typedefs().template_argument(index)
    return data["_M_u"].address.cast(kind.pointer()).dereference()


def pointed(value):
    """What a std::shared_ptr points to, or None."""
    name = value.type.strip_typedefs().name or ""
    return value["_M_ptr"].dereference() if name.startswith("std::shared_ptr<") and int(value["_M_ptr"]) else None


class ValuePrinter:
    def __init__(self, value):
        self.value = content(value)
        self.target = None if self.value is None else pointed(self.value)
        self.kind = "" if self.target is None else self.target.type.unqualified().strip_typedefs().name

    def to_string(self):
        value = self.value
        if value is None:
            return UNDEFINED
        if self.kind == "asl::Instance":
            state = plain(self.target["state"])
            return "{} {}{}{}".format(plain(self.target["object"]), int(self.target["id"]), " in state " + state if state else "",
                                      " (deleted)" if self.target["deleted"] else "")
        if self.kind == "asl::Set":
            return SetPrinter(self.target).to_string()
        if self.kind == "asl::Record":
            return plain(self.target["structure"]["_M_ptr"]["name"])
        kind = value.type.strip_typedefs().name or ""
        if kind == "asl::Enum":
            return plain(value["name"])
        if kind == "asl::Date":
            return "{:04}.{:02}.{:02}".format(*(int(value[f]) for f in ("year", "month", "day")))
        if kind == "asl::Time":
            return "{:02}:{:02}:{:02}".format(*(int(value[f]) for f in ("hour", "minute", "second")))
        if kind == "asl::TimerId":
            return "timer {}".format(int(value["id"]))
        if kind.startswith("std::"):
            return '"' + plain(value) + '"'
        if kind == "bool":
            return "TRUE" if value else "FALSE"
        return str(value)

    def children(self):
        if self.kind == "asl::Instance":
            for name, value in entries(self.target["attributes"]):
                yield plain(name), value
        elif self.kind == "asl::Set":
            yield from SetPrinter(self.target).children()
        elif self.kind == "asl::Record":
            for name, value in zip(elements(self.target["structure"]["_M_ptr"]["members"]), elements(self.target["values"])):
                yield plain(name), value


class SetPrinter:
    def __init__(self, value):
        self.items = value["items_"]

    def to_string(self):
        data = self.items["_M_impl"]
        size = int(data["_M_finish"] - data["_M_start"])
        return "set of {}".format(size) if 0 <= size < 10**9 else "not initialised"

    def children(self):
        if self.to_string() != "not initialised":
            for i, item in enumerate(elements(self.items)):
                yield "[{}]".format(i), item


class ArgsPrinter:
    def __init__(self, value):
        self.values = value["values_"]

    def to_string(self):
        return "inputs"

    def children(self):
        for name, value in entries(self.values):
            yield plain(name), value


class ContextPrinter:
    """All instances of the domain, per object."""

    def __init__(self, value):
        self.value = value

    def to_string(self):
        return "all instances"

    def children(self):
        for name, value in entries(self.value["instances_"]):
            yield plain(name), value


printers = gdb.printing.RegexpCollectionPrettyPrinter("asl")
for name, printer in (("Value", ValuePrinter), ("Set", SetPrinter), ("Args", ArgsPrinter), ("Context", ContextPrinter)):
    printers.add_printer(name, "^asl::" + name + "$", printer)
gdb.printing.register_pretty_printer(None, printers, replace=True)

# Step over what is not ASL.
for functions in ("^asl::", "^std::", "^__gnu_cxx::", r"^operator\(\)"):
    gdb.execute("skip -rfunction " + functions, to_string=True)
