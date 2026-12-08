package negation

# `not` over a reference into data whose parent object exists but lacks the
# final key. OPA plans these lookups with a BreakStmt that leaves the negated
# block early, which must count as the block being undefined, so each of these
# rules is true.

default literal_key := false

literal_key if not data.teams.t0.oncall

default local_key := false

local_key if {
	k := "t0"
	not data.teams[k].oncall
}

default input_key := false

input_key if not data.teams[input.team].oncall

unowned contains r.id if {
	some r in data.resources
	not data.teams[r.team].oncall
}

# Controls: the key is present, so the negation fails.
default present_key := false

present_key if not data.teams.t1.oncall

# A with body whose lookup misses is undefined.
default with_missing := false

with_missing if {
	data.teams.t0.oncall with input.team as "t1"
}

result := {
	"literal_key": literal_key,
	"local_key": local_key,
	"input_key": input_key,
	"unowned": unowned,
	"present_key": present_key,
	"with_missing": with_missing,
}
