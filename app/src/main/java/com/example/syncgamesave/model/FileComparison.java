package com.example.syncgamesave.model;

import lombok.Data;
import lombok.NoArgsConstructor;

/** One row of a mapping's file list: local and cloud state plus whether the bytes match. */
@Data
@NoArgsConstructor
public class FileComparison {
    private String path;
    private boolean localExists;
    private boolean remoteExists;
    private long localModified;
    private long localSize;
    private long remoteModified;
    private long remoteSize;
    private String localSha256;
    private String remoteSha256;
    private boolean identical;
    private String status;
    private String error;
}
