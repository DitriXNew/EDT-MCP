"""Module and object addresses: old releases took file paths, new ones take fqn and moduleType."""

from __future__ import annotations

import re
from typing import Any

from .model import KINDS

FOLDER = {k.folder: k.en for k in KINDS.values()}
KIND = {k.en: k.folder for k in KINDS.values()} | {k.ru: k.folder for k in KINDS.values()}
PATH = re.compile(r"(?:src/)?(?:" + "|".join(FOLDER) + r"|Configuration)/[^\s|`\"\],:;()]*?\.bsl")


def address(path: str) -> str:
    """CommonModules/Цены/Module.bsl → 'CommonModule.Цены Module'."""
    parts = path.removeprefix("src/").split("/")
    kind = parts[-1].removesuffix(".bsl")
    if parts[0] == "Configuration":
        return f"Configuration {kind}"
    out = f"{FOLDER.get(parts[0], parts[0])}.{parts[1]}"
    if len(parts) > 3 and parts[2] in ("Forms", "Commands"):
        out += f".{parts[2][:-1]}.{parts[3]}"
    return f"{out} {kind}"


def file(fqn: str, kind: str = "Module") -> str:
    """The reverse: module address → path inside src."""
    if fqn == "Configuration":
        return f"Configuration/{kind}.bsl"
    p = fqn.split(".")
    out = f"{KIND.get(p[0], p[0])}/{p[1]}"
    if len(p) > 3:
        out += f"/{p[2]}s/{p[3]}"
    return f"{out}/{kind}.bsl"


SAME = {"get_form_layout_snapshot": "formPath", "get_form_screenshot": "formPath", "get_template_screenshot": "templatePath", "validate_form_model": "formFqn", "list_modules": "objectName"}


def adapt(tool: str, args: dict[str, Any], props: dict[str, Any]) -> dict[str, Any]:
    """Arguments of the new schema rewritten for the old one if it still used paths."""
    if "fqn" in args and "fqn" not in props:
        args = dict(args)
        fqn, kind = args.pop("fqn"), args.pop("moduleType", None)
        old = SAME.get(tool)
        if old:
            args[old] = fqn if old in ("formFqn", "objectName") else fqn
        elif "modulePath" in props:
            args["modulePath"] = file(fqn, kind or ("CommandModule" if ".Command." in fqn or fqn.startswith("CommonCommand") else "Module"))
        elif "module" in props:
            args["module"] = file(fqn, kind or "Module")
    if "waitSeconds" in args and props and "waitSeconds" not in props:
        args = {k: v for k, v in args.items() if k != "waitSeconds"}
    if args.get("mode") == "create" and "create" not in (props.get("mode") or {}).get("enum", ["create"]):
        args = {**args, "mode": "replace"}
    if tool == "list_modules" and args.get("nameFilter") == ".form." and "objectName" in props:
        args = {**args, "nameFilter": "/Forms/"}
    if "modules" in args and "modules" not in props and "modulePaths" in props:
        args = dict(args)
        args["modulePaths"] = [file(m["fqn"], m.get("moduleType", "Module")) for m in args.pop("modules")]
    return args


def of_dump(path: str) -> str:
    """Module path in the XML dump → address: Documents/X/Forms/F/Ext/Form/Module.bsl → 'Document.X.Form.F Module'."""
    p = path.replace("Ext/", "").replace("/Form/Module", "/Module")
    return address(p if "/" in p else "Configuration/" + p)
