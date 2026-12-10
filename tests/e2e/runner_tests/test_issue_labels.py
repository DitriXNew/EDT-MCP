"""The issue forms and the labeller that reads them agree.

.github/scripts/issue-labels.js turns the Area, Kind and Risk answers of an issue form into labels by the leading
token of the chosen option. A renamed option, a new area, or a comma inside an option (a multiple-choice answer is
the options joined by ", ") would silently drop a label, so every option of those fields is run through the script.
"""

import json
import os
import re
import shutil
import subprocess
import unittest


ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
FORMS = os.path.join(ROOT, ".github", "ISSUE_TEMPLATE")
SCRIPT = os.path.join(ROOT, ".github", "scripts", "issue-labels.js")
LABELLED = {"Area": "area:", "Kind": "type:", "Risk": "risk:"}
UNLABELLED = {"not sure", "none of these"}


def options_by_label(path):
    """{field label: [option, ...]} for the dropdowns of one form, read without a YAML library."""
    fields, label, in_options = {}, None, False
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            stripped = line.strip()
            match = re.match(r"label:\s*(.+)$", stripped)
            if match:
                label, in_options = match.group(1).strip(), False
            elif stripped == "options:":
                in_options = True
                fields.setdefault(label, [])
            elif in_options and stripped.startswith("- ") and not stripped.startswith("- label:"):
                fields[label].append(stripped[2:].strip())
            elif in_options and stripped and not stripped.startswith("- "):
                in_options = False
    return fields


def labels_for(body):
    program = "process.stdout.write(JSON.stringify(require(process.argv[1]).labelsFor(process.argv[2])))"
    return json.loads(subprocess.check_output(["node", "-e", program, SCRIPT, body], text=True))


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class IssueLabelsTest(unittest.TestCase):

    def test_every_option_of_a_labelled_field_maps_to_its_label(self):
        checked = 0
        for name in sorted(os.listdir(FORMS)):
            if name == "config.yml" or not name.endswith(".yml"):
                continue
            for label, options in options_by_label(os.path.join(FORMS, name)).items():
                if label not in LABELLED:
                    continue
                for option in options:
                    with self.subTest(form=name, field=label, option=option):
                        self.assertNotIn(",", option, "a multiple-choice answer is split on commas")
                        got = labels_for("### %s\n\n%s\n" % (label, option))
                        if option in UNLABELLED:
                            self.assertEqual([], got)
                        else:
                            token = re.match(r"[a-z][a-z0-9-]*", option).group(0)
                            self.assertEqual([LABELLED[label] + token], got)
                        checked += 1
        self.assertGreater(checked, 20, "no labelled dropdowns were found in the issue forms")

    def test_a_multiple_choice_answer_applies_each_label_once(self):
        body = ("### Area\r\n\r\nforms\r\n\r\n### Risk\r\n\r\n"
                "data-loss (can corrupt or destroy a model or configuration or infobase), "
                "security (touches access rights or credentials or exposure)\r\n")
        self.assertEqual(["area:forms", "risk:data-loss", "risk:security"], labels_for(body))

    def test_text_outside_a_form_applies_nothing(self):
        for body in ("", "plain text ### Area\nmetadata", "### Area\n\n_No response_",
                     "### Area\n\nmetadata-extra (x)\n\n### Kind\n\nbug"):
            with self.subTest(body=body):
                self.assertEqual([], labels_for(body))


if __name__ == "__main__":
    unittest.main()
