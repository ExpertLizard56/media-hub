// libmpeg2 includes Android's platform log header for one call, android_errorWriteLog (a security
// event log apps can't write to). Outside the platform it's a no-op, so the copied source stays
// as it was.
#pragma once
#define android_errorWriteLog(tag, subtag) ((void)(tag), (void)(subtag))
