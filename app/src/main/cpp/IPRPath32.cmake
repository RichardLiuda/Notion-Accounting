# NDK 29 Clang supports signed _BitInt(128) on both 32-bit ABIs, where
# __int128 is unavailable. IPR's area sums and orientation predicates need
# the full precision. Keep this spelling change local to those two sources.
set_property(SOURCE
    "${DEPS}/IPR/Source/Core/Path/PathStroke.cpp"
    "${DEPS}/IPR/Source/Core/Path/PathValidity.cpp"
    TARGET_DIRECTORY IPRCore APPEND PROPERTY COMPILE_DEFINITIONS "__int128=_BitInt(128)")
