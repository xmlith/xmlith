# Independent reader for Arrow IPC and Parquet output (test only). Pinned base image and pyarrow.
FROM python@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
RUN pip install --no-cache-dir --root-user-action=ignore pyarrow==26.0.1
COPY readback.py /readback.py
ENTRYPOINT ["python", "-I", "/readback.py"]
