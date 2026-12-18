# Desktop: save the stored image from a message

A text-only model may let you select **仍然发送**. The message then treats the
compressed image as a file and marks that the model did not read it. After the
message is accepted, **下载存储图片** verifies the bytes already stored by Core;
**保存压缩图** opens the native file picker. The selected original is not
retained, downloaded, uploaded again, or opened automatically.

On Desktop this requires the originating device's verified Noise pairing and
a system-trusted HTTPS connection to the same Core. The download uses the
existing owner-checked data-plane endpoint. A different device may see the
message's attachment metadata but cannot use this operation to read its
bytes. Switching the session or connection invalidates the current save.
The destination must be a new file and the destination filesystem must support
hard links for the safe no-overwrite commit; otherwise nothing is published.
Neither a preview in memory nor a staged/unsent upload is downloadable.

This change does not enable browser download, cross-device sharing, fetching
arbitrary file types from Desktop, or retention of original images. Android's
existing authenticated system-document save is a separate implementation.
