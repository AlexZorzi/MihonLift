#!/bin/bash
# qairt.sh <tool> args...: run a QAIRT python tool (e.g. qairt-converter) with $PYTHON.
# QAIRT=path to the Qualcomm AI Runtime SDK (default ~/qairt/2.52.0.261104).
Q=${QAIRT:-$HOME/qairt/2.52.0.261104}
export LD_LIBRARY_PATH=$Q/lib/x86_64-linux-clang${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
tool=$Q/bin/x86_64-linux-clang/$1; shift
exec "${PYTHON:-python3}" -I -c "
import sys; sys.path.insert(0, '$Q/lib/python'); sys.argv = ['$tool'] + sys.argv[1:]
exec(compile(open('$tool').read(), '$tool', 'exec'))" "$@"
