---
name: edt-module-address
description: Load before passing a BSL module to a tool of this server (fqn and moduleType), or when a module address is refused.
metadata:
  edt-mcp-tools: list_modules read_module_source read_method_source get_module_structure write_module_source go_to_definition get_symbol_info get_content_assist get_method_call_hierarchy get_outgoing_structures open_editor set_breakpoint remove_breakpoint apply_quick_fix validate_query
---
# Address a BSL module

- A module is two values: `fqn`, the metadata object that owns it, and `moduleType`, its kind. Never pass a file path.
- Owners: `CommonModule.Calc`, `Catalog.Products`, a form `Catalog.Products.Form.ItemForm` or `CommonForm.Login`, a command `Catalog.Products.Command.Print`, and `Configuration`.
- `moduleType`: `Module`, `ObjectModule`, `ManagerModule`, `RecordSetModule`, `ValueManagerModule`, `CommandModule`, `ManagedApplicationModule`, `OrdinaryApplicationModule`, `SessionModule` or `ExternalConnectionModule`. Omit it when the owner has one module; otherwise the refusal lists the owner's kinds. Keep the kind out of `fqn`.
- Type and kind tokens may be Russian (`Справочник.Products`, `МодульОбъекта`); the name is always the programmatic Name, never the synonym. Answers are canonical English.
- `list_modules` lists the addresses; pass a row unchanged to the read and write tools. A copy source is `fromFqn` plus `fromModuleType`.
- A row marked `outsideMetadata` (a form's `BaseForm` module, a file outside the metadata tree) has no module address: the module tools cannot open it.
