// Import from a same-origin browser client on HTTPS or localhost.
// Call the returned function on logout or when the rider goes off duty.
export function startRiderLocation(riderId, token, onError = console.warn) {
    const url = `/api/riders/${encodeURIComponent(riderId)}/location`;
    const controller = new AbortController();
    const { signal } = controller;
    let sending = false;
    function report() {
        if (signal.aborted || sending) return;
        sending = true;
        navigator.geolocation.getCurrentPosition(async ({ coords }) => {
            try {
                if (signal.aborted) return;
                const response = await fetch(url, {
                    method: "POST",
                    headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
                    body: JSON.stringify({ lat: coords.latitude, lng: coords.longitude }),
                    signal: AbortSignal.any([signal, AbortSignal.timeout(4500)])
                });
                if (!response.ok) throw new Error(`Location update failed (HTTP ${response.status})`);
            } catch (error) {
                if (!signal.aborted) onError(error);
            } finally {
                sending = false;
            }
        }, error => {
            sending = false;
            if (!signal.aborted) onError(error);
        }, { maximumAge: 0, timeout: 4500, enableHighAccuracy: true });
    }
    report();
    const timer = setInterval(report, 5000);
    return () => {
        clearInterval(timer);
        controller.abort();
    };
}
