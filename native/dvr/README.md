# Recording commercial detector

Android Mobile packages an isolated Comskip executable. Its source archives are Comskip 0b0785b320dc15a3cf497a7ed6731a930debee94 and Argtable3 8137dff408a7964fefd66b131c29923d1191f0f0, matching the TV implementation. CMake verifies their SHA256 digests before extraction. Both original license texts are packaged in the application.

The executable links against the same mpv 0.2.1 FFmpeg runtime already used by Mobile and verifies the loaded major versions. It uses background process priority, writes private progress files, and terminates if its parent dies. Android extracts the executable as libnuvio_comskip.so. Normal builds cover all four supported ABIs; an explicit Android Studio ABI injection limits a development build to the requested supported ABIs.

The recording adapter checks input ownership, charging, temperature, available memory, foreground lifecycle and competing media work before starting a scan. It limits decoding threads, owns the child through cancellation and exit, and validates the complete scan against the saved duration before publishing markers. Detection is an explicit device-local choice; a pending flag imported with recording metadata cannot authorize it. The saved media stays unchanged.
