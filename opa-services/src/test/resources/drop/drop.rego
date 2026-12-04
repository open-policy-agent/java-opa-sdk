# Drop policies for DecisionLogPluginDropTest. Regenerate plan.json with:
#
#   opa build -t plan -e system/log/drop -e test/log/drop_default -e test/log/drop_not_boolean \
#     -o bundle.tar.gz drop.rego testdrop.rego && tar xzf bundle.tar.gz -O /plan.json > plan.json
#
# and plan-mask.json, which adds the mask policy, with:
#
#   opa build -t plan -e system/log/drop -e system/log/mask -o bundle.tar.gz drop.rego \
#     ../mask/mask.rego && tar xzf bundle.tar.gz -O /plan.json > plan-mask.json
package system.log

import rego.v1

# The input is the whole decision event, so a rule can look past the decision's own input.
drop if input.path == "health/live"

# Sees the event before masking, so masking the password cannot hide it from this rule.
drop if input.input.password == "secret"
