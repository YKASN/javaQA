import { describe,it,expect } from 'vitest'
import { safeRuntimePayload,parseRunCursor,type RuntimeRun } from '../server/utils/runtimeEvents'

describe('public runtime progress boundary',()=>{
  it('accepts Chat execution stages without releasing drafts',()=>{
    for(const stage of ['queued','preparing','retrieving','generating','verifying','persisting']){
      expect(safeRuntimePayload({status:'running',stage})).toEqual({status:'running',stage})
    }
  })
  it('rejects arbitrary fields, stages and error text',()=>{
    expect(()=>safeRuntimePayload({status:'running',answer:'Unreleased draft.'})).toThrow('unsafe_runtime_event')
    expect(()=>safeRuntimePayload({stage:'A confidential title'})).toThrow('unsafe_runtime_stage')
    expect(()=>safeRuntimePayload({error_code:'A provider response body'})).toThrow('unsafe_runtime_error')
  })
  it('binds cursors to one resource and rejects future positions',()=>{
    const run={id:'run-test',kind:'chat',last_seq:'2'} as RuntimeRun
    expect(parseRunCursor(run,'v1:chat_run:run-test:1:2')).toBe(2)
    expect(()=>parseRunCursor(run,'v1:chat_run:run-other:1:2')).toThrow()
    expect(()=>parseRunCursor(run,'v1:chat_run:run-test:1:3')).toThrow()
  })
})
