package inventory

# Representative policy over a large data set, used to measure how evaluation
# scales with the size of data. InventoryBenchmark generates data.resources and
# data.teams at the size under test, so this fixture has no checked-in data.json.
# The decision returns counts only, so results stay small and the benchmark
# measures evaluation rather than result conversion.

# Resources owned by one of the caller's teams.
visible contains r.id if {
	some r in data.resources
	r.team in input.teams
}

# Tagging and placement violations across every resource.
violations contains msg if {
	some r in data.resources
	not r.tags.cost_center
	msg := sprintf("%s: missing cost_center tag", [r.id])
}

violations contains msg if {
	some r in data.resources
	r.public
	startswith(r.region, "eu-")
	msg := sprintf("%s: public resource in %s", [r.id, r.region])
}

# Resources whose owning team has no on-call contact.
unowned contains r.id if {
	some r in data.resources
	not data.teams[r.team].oncall
}

# Resource count per region.
by_region[region] := count(ids) if {
	some region in {r.region | some r in data.resources}
	ids := [r.id | some r in data.resources; r.region == region]
}

decision := {
	"visible": count(visible),
	"violations": count(violations),
	"unowned": count(unowned),
	"by_region": by_region,
}
