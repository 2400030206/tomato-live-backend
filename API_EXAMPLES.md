# API examples

Set `$base` to the deployed or local base URL.

## Evaluation actors

```powershell
$body = @{
  riders = 100
  restaurants = 10
  customers = 50
  near = @{ lat = 16.5062; lng = 80.6480 }
  rider_capacity = 2
} | ConvertTo-Json -Depth 5
Invoke-RestMethod -Method Post -Uri "$base/api/eval/actors" -ContentType "application/json" -Body $body
```

The route is enabled only with `ENABLE_EVAL_HOOKS=true`.

## Order

```powershell
$headers = @{
  Authorization = "Bearer $customerToken"
  "Idempotency-Key" = "checkout-example-1"
}
$body = @{
  restaurant_id = $restaurantId
  total = 350
  delivery_address = "Example address"
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/api/orders" -Headers $headers -ContentType "application/json" -Body $body
```

## SSE

```sh
curl -N \
  -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -H "Accept: text/event-stream" \
  "$BASE/api/orders/$ORDER_ID/track"
```

## Payment webhook

Use a private test secret and sign the exact raw body with `HMAC-SHA256("<unix timestamp>.<raw body>", secret)`. Never publish the secret or generated tokens.
