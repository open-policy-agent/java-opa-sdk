package nt

lits := json.marshal([1.0, 1e3, 2.50, 0.10, 100, 0.0005, 1700000000.123, 1E+2, -0.0])

converted := json.marshal([to_number("1.0"), to_number("1e3"), to_number("2.50")])

nested := sprintf("%v", [[1.0, 2.50]])

top_level := sprintf("%v %v", [1.0, 2.50])

computed := json.marshal([1.0 + 0, abs(2.50), min([1.0, 2.0])])

kept := json.marshal({"a": 1.0, "b": [2.50], "c": {1.0, 2.50}})

as_yaml := yaml.marshal([1.0, 2.50])

templated := $"{1.0} {1e3} {2.50} {0.0005} {1.0 + 0} {[1.0, 2.50]} {{1.0}}"

rounded := json.marshal([floor(1.0), ceil(1.0), round(1.0), floor(2.50), abs(1.0), floor(1e3)])

sci := $"{1.0E-5} {1.5E300} {0.0005} {1e-7}"

sci_json := json.marshal([1.0E-5, 1.5E300])

written := $"{to_number("+1.0")} {to_number("1.")} {to_number("0x1p4")} {to_number("+2.50")}"
