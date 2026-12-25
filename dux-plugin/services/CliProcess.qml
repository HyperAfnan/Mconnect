import QtQuick
import Quickshell.Io

Process {
    id: proc

    property string actionLabel: ""
    property string stdoutText: ""
    property string stderrText: ""

    signal succeeded(string stdoutText)
    signal failed(string actionLabel, string stderrText, int exitCode)

    running: false

    stdout: SplitParser {
        onRead: line => {
            proc.stdoutText += line + "\n";
        }
    }

    stderr: SplitParser {
        onRead: line => {
            proc.stderrText += line + "\n";
        }
    }

    function run(args) {
        if (proc.running) return false;
        proc.stdoutText = "";
        proc.stderrText = "";
        proc.command = args;
        proc.running = true;
        return true;
    }

    onExited: exitCode => {
        const out = proc.stdoutText;
        const err = proc.stderrText;
        proc.stdoutText = "";
        proc.stderrText = "";
        if (exitCode === 0) {
            proc.succeeded(out);
        } else {
            proc.failed(proc.actionLabel || "Command", err, exitCode);
        }
    }
}
