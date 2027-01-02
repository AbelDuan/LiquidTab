#pragma once
#include <stddef.h>
#include <string.h>

namespace home_process {
// Never grant access from a cached name. The spawner can load the module
// before specialization, and libc's name can lag the actual command line.
struct Excluded {
 int pid{};
 char program[128]{};

 template<class Read>
 bool launcher(int current, const char* name, const char* library, Read read) {
  if(current == pid && name && program[0] && !strcmp(program, name) && library &&
     strncmp(library, "libhyper_os_", 12) && strcmp(library, "libapp_launcher.so") &&
     strcmp(library, "libapp.so")) return false;
  pid = 0;
  char actual[sizeof(program)]{};
  if(!read(actual, sizeof(actual))) return false;
  if(!strcmp(actual, "com.miui.home")) return true;
  // Only a complete package-style name confirmed by both sources qualifies.
  if(name && strchr(actual, '.') && !strchr(actual, '/') && !strcmp(actual, name)) {
   memcpy(program, actual, sizeof(program));
   pid = current;
  }
  return false;
 }
};
}
