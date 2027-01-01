"""The project facts PixelX sends with a Java file: what the other classes it names offer.

    // class UserStore: List<User> items, void save(User user), int count()

The twin is PixelX's editor/ProjectFacts.java (with ProjectIndex.parse): keep both in step.
"""
import re

CLASS = re.compile(r"\b(?:class|interface|enum|record)\s+(\w+)")
METHOD = re.compile(r"^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\s+)*"
                    r"(?:<[^>]*>\s*)?([\w.]+(?:<.*>)?(?:\[\])*)\s+(\w+)\s*\(([^)]*)")
VAR = re.compile(r"\b(int|long|boolean|double|float|char|byte|short|(?:[a-z]\w*\.)*[A-Z]\w*(?:\.[A-Z]\w*)*"
                 r"(?:<[^()=;]*>)?)((?:\[\])*)\s+([a-z_A-Z]\w*)\s*(?=[=;,):])")
STRING = re.compile(r'"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'')
WORD = re.compile(r"\b[A-Z]\w*\b")
MAX_CLASSES, MAX_MEMBERS = 8, 16


def members(code):
    """{class name: [member declarations]} of one file without comments."""
    out, owners, pending, depth = {}, [], None, 0
    for raw in code.split("\n"):
        line = STRING.sub('""', raw)
        member = bool(owners) and depth == owners[-1][1]
        found = CLASS.search(line)
        if found:
            pending = found.group(1)
            out.setdefault(pending, [])
        if member and not found and not re.match(r"\s*private\b", line):
            m = METHOD.match(line)
            if m and m.group(1) not in ("new", "return", "else", "throw", "public", "private", "protected"):
                out[owners[-1][0]].append("%s %s(%s)" % (m.group(1), m.group(2), m.group(3).strip()))
            elif not m:
                v = VAR.search(line)
                if v:
                    out[owners[-1][0]].append("%s%s %s" % (v.group(1), v.group(2), v.group(3)))
        for c in line:
            if c == "{":
                depth += 1
                if pending:
                    owners.append((pending, depth))
                    pending = None
            elif c == "}":
                if owners and depth == owners[-1][1]:
                    owners.pop()
                depth -= 1
    return out


def facts(body, project):
    """Lines for the project classes this file names (not the ones it declares itself)."""
    own = set(CLASS.findall(body))
    lines = []
    for name in dict.fromkeys(WORD.findall(body)):
        if name not in own and project.get(name):
            lines.append("// class %s: %s\n" % (name, ", ".join(project[name][:MAX_MEMBERS])))
            if len(lines) == MAX_CLASSES:
                break
    return "".join(lines)
