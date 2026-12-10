"""Validate Node's LCOV report against the Functions sources indexed by SonarCloud."""

# AI assistance: OpenAI Codex.
import argparse
import os
from pathlib import Path, PurePosixPath
import re


LINE_DATA = re.compile(r"DA:([0-9]+),([0-9]+)")
BRANCH_DATA = re.compile(r"BRDA:([0-9]+),[0-9]+,[0-9]+,([0-9]+|-)")
MAX_SONAR_COUNT = 2**31 - 1  # SonarJS parses hit counts as Java ints.


def validate_report(report: Path, checkout: Path) -> int:
    checkout = checkout.resolve()
    source_root = (checkout / "functions/src").resolve()
    if not source_root.is_relative_to(checkout):
        raise ValueError("functions/src must resolve within the checkout")
    sources = set()
    source_lines = None
    has_line_data = False
    has_covered_line = False

    for entry in report.read_text(encoding="utf-8").splitlines():
        if entry.startswith("SF:"):
            if source_lines is not None:
                raise ValueError("LCOV source record is missing end_of_record")
            filename = entry[3:].replace(os.sep, "/")
            path = PurePosixPath(filename)
            source = checkout / path
            if (
                not path.is_relative_to("functions/src")
                or path.as_posix() != filename
                or ".." in path.parts
                or path.suffix != ".js"
                or not source.resolve().is_relative_to(source_root)
                or not source.is_file()
            ):
                raise ValueError(f"LCOV source must resolve under functions/src: {entry[3:]}")
            sources.add(path)
            source_lines = len(source.read_text(encoding="utf-8").splitlines())
            has_line_data = False
        elif entry.startswith("DA:"):
            data = LINE_DATA.fullmatch(entry)
            if (
                data is None
                or source_lines is None
                or not 1 <= int(data[1]) <= source_lines
                or int(data[2]) > MAX_SONAR_COUNT
            ):
                raise ValueError(f"Invalid LCOV line data: {entry}")
            has_line_data = True
            has_covered_line |= int(data[2]) > 0
        elif entry.startswith("BRDA:"):
            data = BRANCH_DATA.fullmatch(entry)
            if (
                data is None
                or source_lines is None
                or not 1 <= int(data[1]) <= source_lines
                or (data[2] != "-" and int(data[2]) > MAX_SONAR_COUNT)
            ):
                raise ValueError(f"Invalid LCOV branch data: {entry}")
        elif entry == "end_of_record":
            if source_lines is None or not has_line_data:
                raise ValueError("LCOV source record has no line data")
            source_lines = None

    if source_lines is not None:
        raise ValueError("LCOV source record is missing end_of_record")
    if not has_covered_line:
        raise ValueError("LCOV must contain covered lines in Functions production sources")
    return len(sources)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    try:
        count = validate_report(args.report, Path.cwd())
    except (OSError, ValueError) as error:
        raise SystemExit(f"Invalid Functions LCOV report: {error}") from None
    print(f"Validated LCOV for {count} Functions production source file(s)")
