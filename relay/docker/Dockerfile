FROM python:3-alpine
RUN pip install --no-cache-dir -U yt-dlp
COPY relay.py /relay.py
ENV RELAY_HOST=0.0.0.0 RELAY_PORT=8765
EXPOSE 8765
CMD ["python3", "/relay.py"]
