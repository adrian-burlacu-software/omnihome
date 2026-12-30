# Share exactly the same shader bytes with the offscreen test.
set(shader "${CMAKE_CURRENT_LIST_DIR}/apex_sr2.frag")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${shader}")
file(READ "${shader}" text)
string(REPLACE "\\" "\\\\" text "${text}")
string(REPLACE "\"" "\\\"" text "${text}")
string(REPLACE "\n" "\\n\"\n\"" text "${text}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/apex_sr2.inc" "\"${text}\"\n")
