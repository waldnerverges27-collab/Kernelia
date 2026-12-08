cmake_minimum_required(VERSION 3.22.1)
project(kernelia_pty C)

add_library(kpty SHARED kpty.c)
target_compile_options(kpty PRIVATE -Wall -Wextra -Wno-unused-parameter)

find_library(log-lib log)
target_link_libraries(kpty ${log-lib})

add_executable(kprobe_exec kprobe_exec.c)
set_target_properties(kprobe_exec PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
    OUTPUT_NAME "kprobe_exec"
    PREFIX "lib"
    SUFFIX ".so"
)
target_compile_options(kprobe_exec PRIVATE -Wall -Wextra -fPIE)
target_link_options(kprobe_exec PRIVATE -pie)

add_executable(kexec kexec.c kexec_vfs.c)
set_target_properties(kexec PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
    OUTPUT_NAME "kexec"
    PREFIX "lib"
    SUFFIX ".so"
)
target_compile_options(kexec PRIVATE -Wall -Wextra -Wno-unused-parameter -fPIE)
target_link_options(kexec PRIVATE -pie)
