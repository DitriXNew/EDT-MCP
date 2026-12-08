"""E2E: a ScheduledJob's schedule through modify_metadata / create_metadata (issue #1145).

The schedule is an @ExternalProperty top object, not part of the job's .mdo: it is saved as
src/ScheduledJobs/<Name>/Schedule.schedule. modify_metadata replaces the WHOLE schedule from a structured
value (`{}` resets to EDT's default), the assignable listing of get_metadata_details reads it back in the
same grammar, and create_metadata takes the property for a ScheduledJob. A refused value changes nothing.

Every job is created by its test (the fixtures hold no ScheduledJob). Weekdays and months are stored
0-based by EDT (Sunday, January = 0) and serialized as literals (Mon..Sun, Jan..Dec); the wire takes the
platform numbering 1..7 / 1..12 or names.
"""

import json
import xml.etree.ElementTree as ET

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_tree_unchanged,
    split_markdown_row,
    poll_disk_contains_all,
    read_disk,
    tree_snapshot,
    wait_for_project_ready,
    e2e_test,
    _fail,
    PROJECT,
)

_NS = "{http://g5.1c.ru/v8/dt/schedule}"
_ALL_DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]
_ALL_MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]


def _file(job):
    return "src/ScheduledJobs/%s/Schedule.schedule" % job


def _mdo(job):
    return "src/ScheduledJobs/%s/%s.mdo" % (job, job)


def _create(job):
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "ScheduledJob." + job}), "seed " + job)
    wait_for_project_ready()


def _set(fqn, value):
    return call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn, "properties": [{"name": "schedule", "value": value}]})


def _parse(text):
    """The saved schedule as a dict of stored attributes plus weekDays / months / daily lists."""
    root = ET.fromstring(text)
    if root.tag != _NS + "Schedule":
        _fail("Schedule.schedule root must be schedule:Schedule, got %r" % root.tag)
    return {
        "attrs": dict(root.attrib),
        "weekDays": [e.text for e in root.findall("weekDays")],
        "months": [e.text for e in root.findall("months")],
        "daily": [dict(e.attrib) for e in root.findall("dailySchedules")],
    }


def _read_schedule(job, needles=("schedule:Schedule",), check=None, ctx=""):
    text = poll_disk_contains_all(_file(job), list(needles), ctx=ctx or "the schedule file must be written",
                                  check=check)
    return text, _parse(text)


def _schedule_row(fqn):
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
    assert_ok(r, "assignable listing of " + fqn)
    for line in (r.text or "").splitlines():
        cells = split_markdown_row(line)
        if len(cells) >= 4 and cells[0] == "schedule":
            return cells
    _fail("the assignable table of %s has no 'schedule' row:\n%s" % (fqn, (r.text or "")[:1500]))


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_set_writes_schedule_file():
    job = "E2ESchedJob"
    _create(job)
    r = _set("ScheduledJob." + job, {
        "daysRepeatPeriod": 1, "beginTime": "08:00", "weekDays": [1, 2, 3, 4, 5],
        "dailySchedules": [{"beginTime": "09:00:00"}]})
    assert_ok(r, "set a schedule")
    assert "schedule" in (r.structured.get("applied") or []), "schedule must be applied: %r" % (r.structured,)
    _, data = _read_schedule(job, needles=('daysRepeatPeriod="1"',))
    assert data["attrs"].get("beginTime") == "08:00:00", "beginTime in EDT's stored form: %r" % (data["attrs"],)
    assert data["attrs"].get("weeksPeriod", "1") == "1", "weeksPeriod default: %r" % (data["attrs"],)
    assert data["weekDays"] == ["Mon", "Tue", "Wed", "Thu", "Fri"], "weekDays: %r" % (data["weekDays"],)
    assert data["months"] == _ALL_MONTHS, "months default to all twelve: %r" % (data["months"],)
    assert len(data["daily"]) == 1 and data["daily"][0].get("beginTime") == "09:00:00", \
        "one detailed daily schedule: %r" % (data["daily"],)
    mdo = read_disk(_mdo(job))
    assert "<schedule" not in mdo.lower(), "the .mdo carries no schedule element: %s" % mdo[:600]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_read_back_assignable_round_trips():
    job = "E2ESchedRead"
    fqn = "ScheduledJob." + job
    _create(job)
    blank = _schedule_row(fqn)
    assert blank[1] == "SCHEDULE", "kind of the schedule row: %r" % (blank,)
    assert blank[2] in ("", "-"), "a job without a schedule file reads blank: %r" % (blank,)
    assert_ok(_set(fqn, {"daysRepeatPeriod": 1, "beginTime": "03:00", "months": ["Jan", 7]}), "set")
    before, _ = _read_schedule(job, needles=('daysRepeatPeriod="1"',))
    cells = _schedule_row(fqn)
    current = json.loads(cells[2])
    assert current == {"beginTime": "03:00:00", "daysRepeatPeriod": 1, "months": ["Jan", "Jul"]}, \
        "compact read-back in the input grammar: %r" % (cells,)
    assert_ok(_set(fqn, current), "feed the read-back value in again")
    wait_for_project_ready()
    after, _ = _read_schedule(job)
    assert after == before, "the round trip must leave the file identical:\n%s\n---\n%s" % (before, after)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_replace_whole():
    job = "E2ESchedReplace"
    fqn = "ScheduledJob." + job
    _create(job)
    assert_ok(_set(fqn, {"daysRepeatPeriod": 1, "beginTime": "08:00", "weekDays": [1, 2]}), "first schedule")
    _read_schedule(job, needles=('daysRepeatPeriod="1"',))
    assert_ok(_set(fqn, {"repeatPeriodInDay": 3600}), "second schedule replaces the first")
    _, data = _read_schedule(job, needles=('repeatPeriodInDay="3600"',),
                             check=lambda t: 'daysRepeatPeriod="1"' not in t)
    assert data["weekDays"] == _ALL_DAYS, "weekDays back to all seven: %r" % (data["weekDays"],)
    assert data["attrs"].get("beginTime", "00:00:00") == "00:00:00", "beginTime back to default: %r" % (data["attrs"],)
    assert data["attrs"].get("daysRepeatPeriod", "0") == "0", "daysRepeatPeriod back to 0: %r" % (data["attrs"],)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_reset_with_empty_object():
    job = "E2ESchedReset"
    fqn = "ScheduledJob." + job
    _create(job)
    assert_ok(_set(fqn, {"daysRepeatPeriod": 2, "weeksPeriod": 3, "months": [1]}), "set a schedule")
    _read_schedule(job, needles=('daysRepeatPeriod="2"',))
    assert_ok(_set(fqn, {}), "reset with {}")
    _, data = _read_schedule(job, check=lambda t: 'daysRepeatPeriod="2"' not in t)
    assert data["weekDays"] == _ALL_DAYS and data["months"] == _ALL_MONTHS, "EDT default content: %r" % (data,)
    assert data["attrs"].get("weeksPeriod", "1") == "1", "weeksPeriod default: %r" % (data["attrs"],)
    assert json.loads(_schedule_row(fqn)[2]) == {}, "read-back of the default schedule is {}"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_bad_values_refused_tree_unchanged():
    job = "E2ESchedBad"
    fqn = "ScheduledJob." + job
    _create(job)
    before = tree_snapshot()
    cases = [
        ({"months": [1, 13]}, ["months"], ["1..12"]),
        ({"weekDays": [0]}, ["weekDays"], ["1..7"]),
        ({"beginTime": "25:00"}, ["beginTime"], ["HH:MM"]),
        ({"beginDate": "2026-02-30"}, ["beginDate"], ["YYYY-MM-DD"]),
        ({"periodicity": "daily"}, ["periodicity"], ["daysRepeatPeriod"]),
        ("daily", ["schedule"], ["object"]),
    ]
    for value, names, suggests in cases:
        e = assert_error(_set(fqn, value), "refused value %r" % (value,))
        assert_error_quality(e, names=names, suggests=suggests, ctx="bad schedule %r" % (value,))
        assert_tree_unchanged(before, "a refused schedule %r must change nothing" % (value,))


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_batch_atomic():
    job = "E2ESchedAtomic"
    fqn = "ScheduledJob." + job
    _create(job)
    before = tree_snapshot()
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": [
        {"name": "methodName", "value": "Calc.Add"},
        {"name": "schedule", "value": {"months": [14]}}]})
    assert_error(r, "a bad schedule in a batch refuses the whole batch")
    assert_tree_unchanged(before, "neither methodName nor the schedule may be written")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_russian_type_token():
    job = "E2ESchedRu"
    _create(job)
    r = _set("РегламентноеЗадание." + job, {"daysRepeatPeriod": 1, "weekDays": ["Пн", "Среда"],
                                            "months": ["Январь"]})
    assert_ok(r, "Russian type token and Russian names")
    _, data = _read_schedule(job, needles=('daysRepeatPeriod="1"',))
    assert data["weekDays"] == ["Mon", "Wed"], "weekDays from Russian names: %r" % (data["weekDays"],)
    assert data["months"] == ["Jan"], "months from a Russian name: %r" % (data["months"],)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_schedule_not_on_other_kinds():
    name = "E2ESchedNotCatalog"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + name}), "seed a catalog")
    wait_for_project_ready()
    before = tree_snapshot()
    e = assert_error(_set("Catalog." + name, {}), "schedule on a catalog")
    assert_error_quality(e, names=["schedule"], suggests=["assignable"], ctx="schedule is a ScheduledJob property")
    assert_tree_unchanged(before, "a refused property changes nothing")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_create_metadata_scheduled_job_schedule_set_at_creation():
    job = "E2ESchedCreate"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "ScheduledJob." + job, "properties": [
        {"name": "methodName", "value": "Calc.Add"},
        {"name": "schedule", "value": {"daysRepeatPeriod": 1, "beginTime": "06:30"}}]})
    assert_ok(r, "create a job with its method and schedule in one call")
    wait_for_project_ready()
    mdo = poll_disk_contains_all(_mdo(job), ["<methodName>CommonModule.Calc.Add</methodName>"],
                                 ctx="the job's .mdo is written")
    assert "<schedule" not in mdo.lower(), "the .mdo carries no schedule element"
    _, data = _read_schedule(job, needles=('daysRepeatPeriod="1"',), ctx="Schedule.schedule written at creation")
    assert data["attrs"].get("beginTime") == "06:30:00", "beginTime: %r" % (data["attrs"],)
