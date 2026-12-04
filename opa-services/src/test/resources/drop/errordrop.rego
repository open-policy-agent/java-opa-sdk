# Drop policy whose evaluation fails: regex.match lives in opa-builtins-regex, which is not on the
# opa-services classpath. A separate plan because a missing builtin invalidates every entrypoint.
#
#   opa build -t plan -e test/log/drop_error -o bundle.tar.gz errordrop.rego \
#     && tar xzf bundle.tar.gz -O /plan.json > plan-error.json
package test.log

import rego.v1

drop_error if regex.match("^b", input.input.user)
