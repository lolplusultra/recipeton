"""Conservative public policy: validate explicit commands, never invent settings.

No catalogue downloads or private speed/time substitutions are included.
"""
from copy import deepcopy
from cookbook_audit import recipe_settings

POLICY_VERSION = 1


def prepare_recipe(recipe):
    result = deepcopy(recipe)
    recipe_settings(result)
    return result, []
